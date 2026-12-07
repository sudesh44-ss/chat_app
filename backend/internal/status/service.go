package status

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"os"
	"path"
	"strings"
	"sync"
	"time"

	"nexa/wire/internal/identity"
	"nexa/wire/internal/media"
)

const (
	StatusTTL           = 24 * time.Hour
	MaxMetadataPreviewB = 4096
)

var (
	ErrStatusNotFound     = errors.New("status not found or expired")
	ErrStatusForbidden    = errors.New("not authorized to access or revoke status")
	ErrStatusInvalidInput = errors.New("invalid status payload")
)

type StatusViewRecord struct {
	ViewerNxID string `json:"viewer_nx_id"`
	ViewedAtMs int64  `json:"viewed_at_ms"`
}

// StatusRingEntry stores ONLY <= 4 KB encrypted metadata & wrapped CEK (zero permanent cloud media).
type StatusRingEntry struct {
	StatusID       string             `json:"status_id"`
	AuthorNxID     string             `json:"author_nx_id"`
	GroupID        string             `json:"group_id,omitempty"`
	CekWrapped     string             `json:"cek_wrapped,omitempty"`
	BlurredPreview string             `json:"blurred_preview,omitempty"`
	Caption        string             `json:"caption,omitempty"`
	StatusType     string             `json:"status_type"` // TEXT, IMAGE, VIDEO
	MediaObjectKey string             `json:"media_object_key,omitempty"`
	MediaSizeBytes int64              `json:"media_size_bytes,omitempty"`
	Sha256         string             `json:"sha256,omitempty"`
	AudienceMode   string             `json:"audience_mode"` // ALL_CONTACTS, EXCEPT, ONLY_SHARE_WITH, GROUP
	AllowedNxIDs   []string           `json:"allowed_nx_ids,omitempty"`
	ExcludedNxIDs  []string           `json:"excluded_nx_ids,omitempty"`
	DownloadURL    string             `json:"download_url,omitempty"`
	CreatedAtMs    int64              `json:"created_at_ms"`
	ExpiresAtMs    int64              `json:"expires_at_ms"`
	Views          []StatusViewRecord `json:"views,omitempty"`
}

type RelationshipChecker interface {
	IsBlocked(ctx context.Context, userA, userB string) (bool, error)
	IsConnected(ctx context.Context, userA, userB string) (bool, error)
}

type GroupMembershipChecker interface {
	IsMember(ctx context.Context, groupId, userNxId string) (bool, error)
	GetGroupMembers(ctx context.Context, groupId string) ([]string, error)
	GetMemberRole(ctx context.Context, groupId, userNxId string) (string, error)
}

type EventBroadcaster interface {
	BroadcastEventToNxID(nxID string, eventType string, payload interface{})
}

type Store struct {
	mu      sync.RWMutex
	entries map[string]*StatusRingEntry
}

func NewStore() *Store {
	return &Store{entries: make(map[string]*StatusRingEntry)}
}

func (s *Store) Publish(entry StatusRingEntry, now time.Time) (StatusRingEntry, error) {
	if strings.TrimSpace(entry.StatusID) == "" || strings.TrimSpace(entry.AuthorNxID) == "" {
		return StatusRingEntry{}, ErrStatusInvalidInput
	}
	nowMs := now.UnixMilli()
	if entry.CreatedAtMs <= 0 {
		entry.CreatedAtMs = nowMs
	}
	maxExp := entry.CreatedAtMs + StatusTTL.Milliseconds()
	if entry.ExpiresAtMs <= 0 || entry.ExpiresAtMs > maxExp {
		entry.ExpiresAtMs = maxExp
	}
	if len(entry.BlurredPreview) > MaxMetadataPreviewB {
		entry.BlurredPreview = entry.BlurredPreview[:MaxMetadataPreviewB]
	}
	if entry.AudienceMode == "" {
		if entry.GroupID != "" {
			entry.AudienceMode = "GROUP"
		} else {
			entry.AudienceMode = "ALL_CONTACTS"
		}
	}

	s.mu.Lock()
	defer s.mu.Unlock()
	s.pruneLocked(nowMs)
	cp := entry
	s.entries[entry.StatusID] = &cp
	return cp, nil
}

func (s *Store) FeedForUser(
	ctx context.Context,
	viewerNxID string,
	now time.Time,
	rel RelationshipChecker,
	grp GroupMembershipChecker,
) []StatusRingEntry {
	nowMs := now.UnixMilli()
	s.mu.Lock()
	s.pruneLocked(nowMs)
	snapshot := make([]StatusRingEntry, 0, len(s.entries))
	for _, item := range s.entries {
		snapshot = append(snapshot, *item)
	}
	s.mu.Unlock()

	visible := make([]StatusRingEntry, 0, len(snapshot))
	for _, entry := range snapshot {
		if entry.ExpiresAtMs <= nowMs {
			continue
		}
		if entry.AuthorNxID == viewerNxID {
			visible = append(visible, entry)
			continue
		}
		if !isViewerEligible(ctx, viewerNxID, entry, rel, grp) {
			continue
		}
		// Strip full view list from non-authors so viewer privacy is preserved
		sanitized := entry
		sanitized.Views = nil
		visible = append(visible, sanitized)
	}
	return visible
}

func (s *Store) RecordView(statusID, viewerNxID string, now time.Time) (StatusRingEntry, bool, error) {
	nowMs := now.UnixMilli()
	s.mu.Lock()
	defer s.mu.Unlock()
	s.pruneLocked(nowMs)
	entry, ok := s.entries[statusID]
	if !ok {
		return StatusRingEntry{}, false, ErrStatusNotFound
	}
	for _, v := range entry.Views {
		if v.ViewerNxID == viewerNxID {
			return *entry, false, nil
		}
	}
	entry.Views = append(entry.Views, StatusViewRecord{ViewerNxID: viewerNxID, ViewedAtMs: nowMs})
	return *entry, true, nil
}

func (s *Store) Revoke(ctx context.Context, statusID, actorNxID string, grp GroupMembershipChecker) (StatusRingEntry, error) {
	s.mu.Lock()
	entry, ok := s.entries[statusID]
	if !ok {
		s.mu.Unlock()
		return StatusRingEntry{}, ErrStatusNotFound
	}
	cp := *entry
	s.mu.Unlock()

	if cp.AuthorNxID != actorNxID {
		authorizedAdmin := false
		if cp.GroupID != "" && grp != nil {
			if role, err := grp.GetMemberRole(ctx, cp.GroupID, actorNxID); err == nil && role == "ADMIN" {
				authorizedAdmin = true
			}
		}
		if !authorizedAdmin {
			return StatusRingEntry{}, ErrStatusForbidden
		}
	}

	s.mu.Lock()
	delete(s.entries, statusID)
	s.mu.Unlock()
	return cp, nil
}

func (s *Store) PruneExpired(now time.Time) int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.pruneLocked(now.UnixMilli())
}

func (s *Store) pruneLocked(nowMs int64) int {
	removed := 0
	for k, entry := range s.entries {
		if entry.ExpiresAtMs <= nowMs {
			delete(s.entries, k)
			removed++
		}
	}
	return removed
}

func isViewerEligible(
	ctx context.Context,
	viewerNxID string,
	entry StatusRingEntry,
	rel RelationshipChecker,
	grp GroupMembershipChecker,
) bool {
	if entry.GroupID != "" {
		if grp == nil {
			return false
		}
		isMem, err := grp.IsMember(ctx, entry.GroupID, viewerNxID)
		return err == nil && isMem
	}

	if rel != nil {
		if blocked, err := rel.IsBlocked(ctx, entry.AuthorNxID, viewerNxID); err == nil && blocked {
			return false
		}
		if blockedRev, err := rel.IsBlocked(ctx, viewerNxID, entry.AuthorNxID); err == nil && blockedRev {
			return false
		}
		if connected, err := rel.IsConnected(ctx, entry.AuthorNxID, viewerNxID); err != nil || !connected {
			return false
		}
	}

	switch strings.ToUpper(entry.AudienceMode) {
	case "ONLY_SHARE_WITH":
		for _, id := range entry.AllowedNxIDs {
			if id == viewerNxID {
				return true
			}
		}
		return false
	case "EXCEPT":
		for _, id := range entry.ExcludedNxIDs {
			if id == viewerNxID {
				return false
			}
		}
		return true
	default:
		return true
	}
}

type Handler struct {
	store     *Store
	idRepo    identity.IdentityRepository
	rel       RelationshipChecker
	grp       GroupMembershipChecker
	blobStore *media.EphemeralBlobStore
	hub       EventBroadcaster
	muAdmins  sync.RWMutex
	adminsOnly map[string]bool
}

func NewHandler(
	store *Store,
	idRepo identity.IdentityRepository,
	rel RelationshipChecker,
	grp GroupMembershipChecker,
	blobStore *media.EphemeralBlobStore,
	hub EventBroadcaster,
) *Handler {
	return &Handler{
		store:      store,
		idRepo:     idRepo,
		rel:        rel,
		grp:        grp,
		blobStore:  blobStore,
		hub:        hub,
		adminsOnly: make(map[string]bool),
	}
}

func (h *Handler) SetGroupStatusAdminsOnly(groupID string, adminsOnly bool) {
	h.muAdmins.Lock()
	defer h.muAdmins.Unlock()
	h.adminsOnly[groupID] = adminsOnly
}

func (h *Handler) IsGroupStatusAdminsOnly(groupID string) bool {
	h.muAdmins.RLock()
	defer h.muAdmins.RUnlock()
	return h.adminsOnly[groupID]
}

func (h *Handler) RegisterRoutes(mux *http.ServeMux) {
	mux.HandleFunc("/api/v1/status/publish", h.handlePublish)
	mux.HandleFunc("/api/v1/status/feed", h.handleFeed)
	mux.HandleFunc("/api/v1/status/view", h.handleView)
	mux.HandleFunc("/api/v1/status/revoke", h.handleRevoke)
}

func (h *Handler) authenticate(r *http.Request) (*identity.Session, error) {
	token := strings.TrimSpace(strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer "))
	if token == "" {
		return nil, errors.New("missing Authorization")
	}
	sess, ok := h.idRepo.GetSession(token)
	if !ok || sess == nil || sess.IsRevoked || (sess.ExpiresAt > 0 && time.Now().UnixMilli() > sess.ExpiresAt) {
		return nil, errors.New("invalid or expired session")
	}
	return sess, nil
}

func (h *Handler) handlePublish(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	r.Body = http.MaxBytesReader(w, r.Body, 16*1024)
	var req struct {
		StatusID       string   `json:"status_id"`
		GroupID        string   `json:"group_id"`
		CekWrapped     string   `json:"cek_wrapped"`
		BlurredPreview string   `json:"blurred_preview"`
		Caption        string   `json:"caption"`
		StatusType     string   `json:"status_type"`
		HasMedia       bool     `json:"has_media"`
		MediaSizeBytes int64    `json:"media_size_bytes"`
		Sha256         string   `json:"sha256"`
		AudienceMode   string   `json:"audience_mode"`
		AllowedNxIDs   []string `json:"allowed_nx_ids"`
		ExcludedNxIDs  []string `json:"excluded_nx_ids"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	if req.MediaSizeBytes > media.MaxStatusMediaBytes {
		http.Error(w, "Status media exceeds 15 MB compressed cap", http.StatusRequestEntityTooLarge)
		return
	}
	if req.GroupID != "" && h.grp != nil {
		okMem, _ := h.grp.IsMember(r.Context(), req.GroupID, sess.NxID)
		if !okMem {
			http.Error(w, "Not a member of group", http.StatusForbidden)
			return
		}
		if h.IsGroupStatusAdminsOnly(req.GroupID) {
			role, _ := h.grp.GetMemberRole(r.Context(), req.GroupID, sess.NxID)
			if role != "ADMIN" {
				http.Error(w, "Group status posting is restricted to admins", http.StatusForbidden)
				return
			}
		}
	}

	statusID := strings.TrimSpace(req.StatusID)
	if statusID == "" {
		statusID = fmt.Sprintf("st_%s_%d", sess.NxID, time.Now().UnixNano())
	}

	var objectKey, uploadURL, downloadURL string
	if req.HasMedia && h.blobStore != nil {
		cleanID := path.Base(statusID)
		objectKey = fmt.Sprintf("status_24h/%s/%s.enc", sess.NxID, cleanID)
		expiresAt := time.Now().Add(StatusTTL).Unix()
		scheme := "http"
		if proto := r.Header.Get("X-Forwarded-Proto"); proto != "" {
			scheme = strings.Split(proto, ",")[0]
		} else if r.TLS != nil {
			scheme = "https"
		}
		if r2Base := strings.TrimRight(os.Getenv("R2_PUBLIC_BASE_URL"), "/"); r2Base != "" {
			uploadURL = fmt.Sprintf("%s/%s", r2Base, objectKey)
			downloadURL = uploadURL
		} else {
			sig := h.blobStore.SignTicket(objectKey, expiresAt, req.Sha256)
			ticketURL := fmt.Sprintf("%s://%s/api/v1/media/blob?key=%s&exp=%d&hash=%s&sig=%s",
				scheme, r.Host, url.QueryEscape(objectKey), expiresAt, url.QueryEscape(req.Sha256), sig)
			uploadURL = ticketURL
			downloadURL = ticketURL
		}
	}

	entry, err := h.store.Publish(StatusRingEntry{
		StatusID:       statusID,
		AuthorNxID:     sess.NxID,
		GroupID:        strings.TrimSpace(req.GroupID),
		CekWrapped:     req.CekWrapped,
		BlurredPreview: req.BlurredPreview,
		Caption:        req.Caption,
		StatusType:     strings.ToUpper(strings.TrimSpace(req.StatusType)),
		MediaObjectKey: objectKey,
		MediaSizeBytes: req.MediaSizeBytes,
		Sha256:         req.Sha256,
		AudienceMode:   req.AudienceMode,
		AllowedNxIDs:   req.AllowedNxIDs,
		ExcludedNxIDs:  req.ExcludedNxIDs,
		DownloadURL:    downloadURL,
	}, time.Now())
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	}

	if h.hub != nil && entry.GroupID != "" && h.grp != nil {
		members, _ := h.grp.GetGroupMembers(r.Context(), entry.GroupID)
		for _, m := range members {
			if m != "" && m != sess.NxID {
				h.hub.BroadcastEventToNxID(m, "STATUS_RING_AVAILABLE", map[string]interface{}{
					"status_id":     entry.StatusID,
					"author_nx_id":  entry.AuthorNxID,
					"group_id":      entry.GroupID,
					"expires_at_ms": entry.ExpiresAtMs,
				})
			}
		}
	}

	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"status":       "PUBLISHED_24H",
		"entry":        entry,
		"upload_url":   uploadURL,
		"download_url": downloadURL,
	})
}

func (h *Handler) handleFeed(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	items := h.store.FeedForUser(r.Context(), sess.NxID, time.Now(), h.rel, h.grp)
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"statuses": items,
	})
}

func (h *Handler) handleView(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req struct {
		StatusID string `json:"status_id"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil || strings.TrimSpace(req.StatusID) == "" {
		http.Error(w, "status_id required", http.StatusBadRequest)
		return
	}
	entry, isNew, err := h.store.RecordView(strings.TrimSpace(req.StatusID), sess.NxID, time.Now())
	if err != nil {
		http.Error(w, err.Error(), http.StatusNotFound)
		return
	}
	if isNew && h.hub != nil && entry.AuthorNxID != sess.NxID {
		h.hub.BroadcastEventToNxID(entry.AuthorNxID, "PACKET_STATUS_VIEWED_ACK", map[string]interface{}{
			"status_id":    entry.StatusID,
			"viewer_nx_id": sess.NxID,
			"viewed_at_ms": time.Now().UnixMilli(),
		})
	}
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"status_id":  entry.StatusID,
		"view_count": len(entry.Views),
	})
}

func (h *Handler) handleRevoke(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost && r.Method != http.MethodDelete {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	statusID := strings.TrimSpace(r.URL.Query().Get("status_id"))
	if statusID == "" {
		var req struct {
			StatusID string `json:"status_id"`
		}
		_ = json.NewDecoder(r.Body).Decode(&req)
		statusID = strings.TrimSpace(req.StatusID)
	}
	if statusID == "" {
		http.Error(w, "status_id required", http.StatusBadRequest)
		return
	}
	revoked, err := h.store.Revoke(r.Context(), statusID, sess.NxID, h.grp)
	if err != nil {
		if err == ErrStatusForbidden {
			http.Error(w, err.Error(), http.StatusForbidden)
			return
		}
		http.Error(w, err.Error(), http.StatusNotFound)
		return
	}
	if revoked.MediaObjectKey != "" && h.blobStore != nil {
		h.blobStore.Purge(revoked.MediaObjectKey)
	}
	if h.hub != nil && revoked.GroupID != "" && h.grp != nil {
		members, _ := h.grp.GetGroupMembers(r.Context(), revoked.GroupID)
		for _, m := range members {
			if m != "" {
				h.hub.BroadcastEventToNxID(m, "PACKET_STATUS_REVOKE", map[string]interface{}{
					"status_id": revoked.StatusID,
					"group_id":  revoked.GroupID,
				})
			}
		}
	}
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"status":    "REVOKED",
		"status_id": revoked.StatusID,
	})
}
