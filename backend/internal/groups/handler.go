package groups

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"strings"
	"time"
	"github.com/google/uuid"

	"nexa/wire/internal/identity"
)

type HubBroadcaster interface {
	BroadcastEventToNxID(nxId string, eventType string, payload interface{})
}

type Handler struct {
	repo         GroupRepository
	identityRepo identity.IdentityRepository
	hub          HubBroadcaster
	mailbox      *GroupMailbox
	mediaPurger  func(objectID string)
	// gov holds role epochs, rotated invite tokens, the approval queue and read watermarks.
	gov *GovernanceStore
	// persona holds NEXA-exclusive per-group nicknames (never the global profile).
	persona *PersonaStore
}

func NewHandler(repo GroupRepository, identityRepo identity.IdentityRepository, hub HubBroadcaster) *Handler {
	return &Handler{
		repo:         repo,
		identityRepo: identityRepo,
		hub:          hub,
		mailbox:      NewGroupMailbox(),
		gov:          NewGovernanceStore(),
	}
}

// SetPersonaStore injects the per-group persona store once it has been constructed.
func (h *Handler) SetPersonaStore(persona *PersonaStore) {
	h.persona = persona
}

// SetMediaPurger injects the R2 blob deletion callback. It must be called after the ephemeral media
// store exists (the group handler is constructed first in main.go).
func (h *Handler) SetMediaPurger(fn func(objectID string)) {
	h.mediaPurger = fn
}

// hydrateGovernance loads the durable governance state for a group once per process. Without this a
// restart would reset role_epoch, the rotated invite token and the approval gate.
func (h *Handler) hydrateGovernance(ctx context.Context, groupID string) {
	if groupID == "" || h.gov.IsHydrated(groupID) {
		return
	}
	h.gov.MarkHydrated(groupID)
	store, ok := h.repo.(GovernancePersistence)
	if !ok {
		return
	}
	if state, err := store.LoadGovernance(ctx, groupID); err == nil {
		h.gov.Hydrate(groupID, state)
	}
}

// persistGovernance writes the epoch / approval gate / rotated invite back to the group record.
func (h *Handler) persistGovernance(ctx context.Context, groupID string) {
	if groupID == "" {
		return
	}
	store, ok := h.repo.(GovernancePersistence)
	if !ok {
		return
	}
	_ = store.SaveGovernance(ctx, groupID, h.gov.Snapshot(groupID))
}

// governRecord hydrates governance and mirrors it onto an outgoing group record so clients see the
// current role_epoch, approval gate, pending join requests, topics, badges, and restrictions.
func (h *Handler) governRecord(ctx context.Context, rec *GroupRecord, viewerNxID string) *GroupRecord {
	if rec == nil {
		return nil
	}
	h.hydrateGovernance(ctx, rec.GroupID)
	rec.RoleEpoch = h.gov.Epoch(rec.GroupID)
	rec.ApproveNewMembers = h.gov.RequiresApproval(rec.GroupID)
	rec.SlowModeSeconds = h.gov.SlowMode(rec.GroupID)
	topicsEnabled, hideService, rulesText := h.gov.PowerSettings(rec.GroupID)
	rec.TopicsEnabled = topicsEnabled
	rec.HideServiceMessages = hideService
	rec.RulesText = rulesText
	rec.Topics = h.gov.Topics(rec.GroupID)
	rec.Restrictions = h.gov.ActiveRestrictions(rec.GroupID, time.Now().UnixMilli())
	for _, member := range rec.Members {
		if member == nil {
			continue
		}
		if title := h.gov.CustomTitle(rec.GroupID, member.UserNxID); title != "" {
			member.CustomTitle = title
		}
		member.RemainAnonymous = h.gov.RemainAnonymous(rec.GroupID, member.UserNxID)
	}
	// The approval queue is admin-only: a plain member must never learn who is waiting to join.
	if viewerNxID != "" {
		if role, err := h.repo.GetMemberRole(ctx, rec.GroupID, viewerNxID); err == nil && strings.EqualFold(role, RoleAdmin) {
			rec.PendingJoins = h.gov.PendingJoins(rec.GroupID)
		}
	}
	return rec
}

// PurgeExpiredGroupMedia deletes every R2 blob whose 20-day buffer elapsed and keeps a metadata-only
// seeder tombstone for already-downloaded copies. Returns the number of purged blobs.
func (h *Handler) PurgeExpiredGroupMedia() int {
	objectIDs := h.mailbox.PurgeExpiredMediaIDs()
	for _, objectID := range objectIDs {
		if h.mediaPurger != nil {
			h.mediaPurger(objectID)
		}
	}
	return len(objectIDs)
}

// adjustGroupMedia drops removed members from the eligible-recipient snapshots and deletes any blob
// that no eligible member is still waiting for.
func (h *Handler) adjustGroupMedia(groupID string, removedNxIDs []string) {
	for _, objectID := range h.mailbox.AdjustMediaRecipients(groupID, removedNxIDs) {
		if h.mediaPurger != nil {
			h.mediaPurger(objectID)
		}
	}
}

func (h *Handler) RegisterRoutes(mux *http.ServeMux) {
	mux.HandleFunc("/api/v1/groups", h.handleGroupsRoot)
	mux.HandleFunc("/api/v1/groups/my", h.handleMyGroups)
	mux.HandleFunc("/api/v1/groups/members/add", h.handleAddMembers)
	mux.HandleFunc("/api/v1/groups/members/remove", h.handleRemoveMembers)
	mux.HandleFunc("/api/v1/groups/members/leave", h.handleLeaveGroup)
	mux.HandleFunc("/api/v1/groups/permissions", h.handleUpdatePermissions)
	mux.HandleFunc("/api/v1/groups/info", h.handleUpdateInfo)
	mux.HandleFunc("/api/v1/groups/media/register", h.handleRegisterGroupMedia)
	mux.HandleFunc("/api/v1/groups/media/downloaded", h.handleConfirmGroupMediaDownload)
	mux.HandleFunc("/api/v1/groups/media/seeders", h.handleGroupMediaSeeders)
	mux.HandleFunc("/api/v1/groups/history/stubs", h.handleHistoryStubs)
	// Join-by-invite: the only path that feeds the admin approval queue (pending_joins).
	mux.HandleFunc("/api/v1/groups/join", h.handleJoinGroup)
	// Advanced governance (#11-#13, #27): invite rotation, approval queue, read watermarks.
	mux.HandleFunc("/api/v1/groups/invite/reset", h.handleInviteReset)
	mux.HandleFunc("/api/v1/groups/invite/settings", h.handleInviteApprovalSettings)
	mux.HandleFunc("/api/v1/groups/invite/approve", h.handleInviteApprove)
	mux.HandleFunc("/api/v1/groups/invite/decline", h.handleInviteDecline)
	mux.HandleFunc("/api/v1/groups/receipts", h.handleGroupReceipts)
	// Slow Mode: admin-set per-member posting interval.
	mux.HandleFunc("/api/v1/groups/slow-mode", h.handleSlowMode)
	mux.HandleFunc("/api/v1/groups/info-permission", h.handleUpdateInfoPermission)
	mux.HandleFunc("/api/v1/groups/reactions", h.handleReaction)

	// NEXA-exclusive per-group persona nickname.
	mux.HandleFunc("PATCH /api/v1/groups/{groupId}/persona", h.handleGroupPersona)
	mux.HandleFunc("GET /api/v1/groups/{groupId}/persona", h.handleGroupPersona)
	// Telegram-exclusive power features: topics, anonymous admin & custom titles, granular restrictions.
	mux.HandleFunc("/api/v1/groups/power/settings", h.handlePowerSettings)
	mux.HandleFunc("/api/v1/groups/topics/create", h.handleCreateTopic)
	mux.HandleFunc("/api/v1/groups/admin/badge", h.handleAdminBadge)
	mux.HandleFunc("/api/v1/groups/members/restrict", h.handleRestrictMember)
	// Signal-exclusive Group Invite Message Request gate
	mux.HandleFunc("/api/v1/groups/invites/pending", h.handlePendingInvites)
	mux.HandleFunc("/api/v1/groups/invites/respond", h.handleRespondInvite)
}

func (h *Handler) authenticate(r *http.Request) (*identity.Session, error) {
	authHeader := r.Header.Get("Authorization")
	if authHeader == "" {
		return nil, errors.New("missing Authorization header")
	}
	token := strings.TrimSpace(strings.TrimPrefix(authHeader, "Bearer "))
	if token == "" {
		return nil, errors.New("invalid Authorization header")
	}
	sess, ok := h.identityRepo.GetSession(token)
	if !ok || sess == nil || sess.IsRevoked {
		return nil, errors.New("invalid or revoked session")
	}
	return sess, nil
}

func (h *Handler) handleGroupsRoot(w http.ResponseWriter, r *http.Request) {
	switch r.Method {
	case http.MethodPost:
		h.handleCreateGroup(w, r)
	case http.MethodGet:
		sess, err := h.authenticate(r)
		if err != nil {
			http.Error(w, err.Error(), http.StatusUnauthorized)
			return
		}
		groupID := strings.TrimSpace(r.URL.Query().Get("group_id"))
		if groupID == "" {
			list, err := h.repo.ListGroupsForUser(r.Context(), sess.NxID)
			if err != nil {
				http.Error(w, "Internal server error", http.StatusInternalServerError)
				return
			}
			if list == nil {
				list = []*GroupRecord{}
			}
			for i, rec := range list {
				list[i] = h.governRecord(r.Context(), rec, sess.NxID)
			}
			w.Header().Set("Content-Type", "application/json")
			json.NewEncoder(w).Encode(map[string]interface{}{
				"groups": list,
				"total":  len(list),
			})
			return
		}
		rec, err := h.repo.GetGroup(r.Context(), groupID, sess.NxID)
		if err != nil {
			http.Error(w, "Group not found", http.StatusNotFound)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(h.governRecord(r.Context(), rec, sess.NxID))
	default:
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
	}
}

func (h *Handler) handleCreateGroup(w http.ResponseWriter, r *http.Request) {
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	r.Body = http.MaxBytesReader(w, r.Body, 128*1024)
	var req CreateGroupRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}

			rec, err := h.repo.CreateGroup(r.Context(), sess.NxID, req)
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	}
	// Seed the runtime governance store with the group's initial invite so no separate load is needed.
	h.gov.MarkHydrated(rec.GroupID)
	h.gov.Hydrate(rec.GroupID, GovernanceState{InviteToken: rec.InviteToken})


	// Push real-time GROUP_CREATED / ADDED_TO_GROUP WebSocket events to every non-creator member
	if h.hub != nil {
		for _, member := range rec.Members {
			if member.UserNxID == sess.NxID || member.MembershipState != StateActive {
				continue
			}
			memberView := cloneGroupForViewer(rec, member.UserNxID)
			h.hub.BroadcastEventToNxID(member.UserNxID, "GROUP_CREATED", memberView)
			h.hub.BroadcastEventToNxID(member.UserNxID, "ADDED_TO_GROUP", memberView)
		}
	}

	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(http.StatusCreated)
	json.NewEncoder(w).Encode(rec)
}

func (h *Handler) handleMyGroups(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	list, err := h.repo.ListGroupsForUser(r.Context(), sess.NxID)
	if err != nil {
		http.Error(w, "Internal server error", http.StatusInternalServerError)
		return
	}
	if list == nil {
		list = []*GroupRecord{}
	}
	for i, rec := range list {
		list[i] = h.governRecord(r.Context(), rec, sess.NxID)
	}
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"groups": list,
		"total":  len(list),
	})
}

func (h *Handler) handleAddMembers(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req AddMembersRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	if req.RequireAcceptIfUnknown {
		if !h.requireAdmin(r.Context(), groupID, sess.NxID) {
			http.Error(w, ErrUnauthorizedAction.Error(), http.StatusForbidden)
			return
		}
		rec, getErr := h.repo.GetGroup(r.Context(), groupID, sess.NxID)
		if getErr != nil || rec == nil {
			http.Error(w, ErrGroupNotFound.Error(), http.StatusNotFound)
			return
		}
		inviterName := sess.NxID
		if h.identityRepo != nil {
			if acc, ok := h.identityRepo.GetAccountByNxID(sess.NxID); ok && acc != nil && strings.TrimSpace(acc.ProfileName) != "" {
				inviterName = strings.TrimSpace(acc.ProfileName)
			}
		}
		nowMs := time.Now().UnixMilli()
		queued := make([]PendingGroupInvite, 0, len(req.MemberNxIDs))
		for _, rawTarget := range req.MemberNxIDs {
			targetID := strings.TrimSpace(rawTarget)
			if targetID == "" || targetID == sess.NxID {
				continue
			}
			inv := PendingGroupInvite{
				InviteID:    "ginv_" + uuid.New().String()[:8],
				GroupID:     groupID,
				GroupTitle:  rec.Title,
				MemberCount: len(rec.Members),
				InviterNxID: sess.NxID,
				InviterName: inviterName,
				CreatedAt:   nowMs,
			}
			h.gov.AddPendingInvite(targetID, inv)
			queued = append(queued, inv)
			if h.hub != nil {
				h.hub.BroadcastEventToNxID(targetID, "GROUP_INVITE_REQUEST", inv)
			}
		}
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(map[string]interface{}{
			"group_id":        groupID,
			"pending_invites": queued,
			"status":          "INVITE_REQUEST_SENT",
		})
		return
	}
	rec, added, err := h.repo.AddMembers(r.Context(), sess.NxID, groupID, req.MemberNxIDs)
	if err != nil {
		switch {
		case errors.Is(err, ErrGroupNotFound):
			http.Error(w, err.Error(), http.StatusNotFound)
		case errors.Is(err, ErrUnauthorizedAction):
			http.Error(w, err.Error(), http.StatusForbidden)
		default:
			http.Error(w, err.Error(), http.StatusBadRequest)
		}
		return
	}

	if h.hub != nil {
		addedSet := make(map[string]bool)
		for _, m := range added {
			addedSet[m.UserNxID] = true
			memberView := cloneGroupForViewer(rec, m.UserNxID)
			h.hub.BroadcastEventToNxID(m.UserNxID, "ADDED_TO_GROUP", memberView)
		}
		for _, m := range rec.Members {
			if m.MembershipState == StateActive && !addedSet[m.UserNxID] && m.UserNxID != sess.NxID {
				h.hub.BroadcastEventToNxID(m.UserNxID, "GROUP_UPDATED", cloneGroupForViewer(rec, m.UserNxID))
			}
		}
	}

	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(h.governRecord(r.Context(), rec, sess.NxID))
}

func (h *Handler) handleRemoveMembers(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req RemoveMembersRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	if groupID == "" {
		http.Error(w, "group_id is required", http.StatusBadRequest)
		return
	}
	role, err := h.repo.GetMemberRole(r.Context(), groupID, sess.NxID)
	if err != nil {
		http.Error(w, "Only active group admins can remove members", http.StatusForbidden)
		return
	}
	if role != RoleAdmin {
		http.Error(w, ErrUnauthorizedAction.Error(), http.StatusForbidden)
		return
	}

	removed := make([]string, 0, len(req.MemberNxIDs))
	for _, raw := range req.MemberNxIDs {
		memberID := strings.TrimSpace(raw)
		// An admin leaving must use the leave endpoint so the removal is attributed correctly.
		if memberID == "" || memberID == sess.NxID {
			continue
		}
		if err := h.repo.RemoveMember(r.Context(), groupID, memberID); err != nil {
			http.Error(w, err.Error(), http.StatusInternalServerError)
			return
		}
		removed = append(removed, memberID)
		if h.hub != nil {
			h.hub.BroadcastEventToNxID(memberID, "GROUP_MEMBER_REMOVED", map[string]interface{}{
				"group_id":          groupID,
				"member_nx_id":      memberID,
				"removed_by_nx_id":  sess.NxID,
				"membership_state":  StateRemoved,
				"rotate_sender_keys": true,
			})
		}
	}

	// Dropping a member also removes them from every pending media downloader set. If nobody
	// eligible is still waiting, the R2 blob is deleted immediately instead of lingering.
	h.adjustGroupMedia(groupID, removed)

	// Scenario 11: removing the last admin must not leave the group headless.
	if promoted, epoch := h.promoteIfHeadless(r.Context(), groupID); promoted != "" {
		h.broadcastToMembers(r.Context(), groupID, "GROUP_ADMIN_PROMOTED", map[string]interface{}{
			"group_id":     groupID,
			"member_nx_id": promoted,
			"role":         RoleAdmin,
			"role_epoch":   epoch,
		})
	}
	// Scenario 22: zero-trace scrub of governance state for removed accounts.
	for _, removedID := range removed {
		h.gov.ForgetMember(groupID, removedID)
	}

	// Remaining active members receive the updated roster and an explicit key-rotation trigger so
	// they immediately invalidate the removed member's sender key (forward secrecy).
	if h.hub != nil {
		if rec, getErr := h.repo.GetGroup(r.Context(), groupID, sess.NxID); getErr == nil && rec != nil {
			for _, member := range rec.Members {
				if member.MembershipState == StateActive && member.UserNxID != sess.NxID {
					h.hub.BroadcastEventToNxID(member.UserNxID, "GROUP_MEMBER_REMOVED", cloneGroupForViewer(rec, member.UserNxID))
				}
			}
			h.hub.BroadcastEventToNxID(sess.NxID, "GROUP_UPDATED", rec)
		}
	}

	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"group_id":               groupID,
		"removed_member_nx_ids":  removed,
		"rotate_sender_keys":     true,
	})
}

func (h *Handler) handleLeaveGroup(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req LeaveGroupRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	if groupID == "" {
		http.Error(w, "group_id is required", http.StatusBadRequest)
		return
	}
	isMember, err := h.repo.IsMember(r.Context(), groupID, sess.NxID)
	if err != nil || !isMember {
		http.Error(w, "User is not an active member of this group", http.StatusForbidden)
		return
	}
	members, _ := h.repo.GetGroupMembers(r.Context(), groupID)
	if err := h.repo.RemoveMember(r.Context(), groupID, sess.NxID); err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	// A leaver never holds a pending download slot: free it and delete the blob if this was the last
	// eligible recipient still owing a download.
	h.adjustGroupMedia(groupID, []string{sess.NxID})
	// Scenario 11: a group must never become headless. Promote the earliest remaining member.
	promoted, roleEpoch := h.promoteIfHeadless(r.Context(), groupID)
	// Scenario 22: zero-trace scrub of the departing member's governance state.
	h.gov.ForgetMember(groupID, sess.NxID)

	if h.hub != nil {
		for _, memberID := range members {
			if memberID == "" || memberID == sess.NxID {
				continue
			}
			h.hub.BroadcastEventToNxID(memberID, "GROUP_MEMBER_LEFT", map[string]interface{}{
				"group_id":           groupID,
				"member_nx_id":       sess.NxID,
				"membership_state":   StateLeft,
				"rotate_sender_keys": true,
			})
			if promoted != "" {
				h.hub.BroadcastEventToNxID(memberID, "GROUP_ADMIN_PROMOTED", map[string]interface{}{
					"group_id":     groupID,
					"member_nx_id": promoted,
					"role":         RoleAdmin,
					"role_epoch":   roleEpoch,
				})
			}
		}
		h.hub.BroadcastEventToNxID(sess.NxID, "GROUP_LEFT", map[string]interface{}{"group_id": groupID})
	}

	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{"group_id": groupID, "left": true})
}

// handleRegisterGroupMedia records the single-upload R2 object and its reference counter. The blob
// itself lives in R2; the backend only tracks how many active members still owe a download.
func (h *Handler) handleRegisterGroupMedia(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req GroupMediaRegisterRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	isMember, err := h.repo.IsMember(r.Context(), groupID, sess.NxID)
	if err != nil || !isMember {
		http.Error(w, "User is not an active member of this group", http.StatusForbidden)
		return
	}
	members, err := h.repo.GetGroupMembers(r.Context(), groupID)
	if err != nil {
		http.Error(w, err.Error(), http.StatusNotFound)
		return
	}
	// Scenario 19: the same file forwarded again inside this group reuses the single staged object, so
	// no duplicate ref-count (and no second R2 upload) happens.
	if existing := h.mailbox.FindMediaBySHA(groupID, req.SHA256); existing != nil {
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(GroupMediaRefResponse{
			ObjectID:           existing.ObjectID,
			GroupID:            existing.GroupID,
			SHA256:             existing.SHA256,
			TransferID:         existing.TransferID,
			RemainingDownloads: existing.RemainingDownloads,
			TotalRecipients:    existing.TotalRecipients,
			ExpiresAt:          existing.ExpiresAt.UnixMilli(),
		})
		return
	}
	ref, err := h.mailbox.RegisterMediaWithTransfer(
		req.ObjectID, groupID, req.SHA256, sess.NxID, req.TransferID, members,
	)
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	}

	// Record a sanitized, key-stripped history descriptor so members who join later see only an
	// "expired media" stub. This record can never reference the R2 object or its CEK.
	if strings.TrimSpace(req.MediaCategory) != "" {
		sentAt := time.Now()
		if req.SentAt > 0 {
			sentAt = time.UnixMilli(req.SentAt)
		}
		displayName := req.SenderDisplayName
		if strings.TrimSpace(displayName) == "" {
			displayName = sess.NxID
		}
		_, _ = h.mailbox.RecordMediaHistoryStub(
			groupID, sess.NxID, displayName, req.MediaCategory, sentAt,
		)
	}

	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(GroupMediaRefResponse{
		ObjectID:           ref.ObjectID,
		GroupID:            ref.GroupID,
		SHA256:             ref.SHA256,
		TransferID:         ref.TransferID,
		RemainingDownloads: ref.RemainingDownloads,
		TotalRecipients:    ref.TotalRecipients,
		ExpiresAt:          ref.ExpiresAt.UnixMilli(),
	})
}

// handleConfirmGroupMediaDownload decrements the reference counter and reports whether the R2 object
// can be deleted immediately (all active members have downloaded it).
func (h *Handler) handleConfirmGroupMediaDownload(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req GroupMediaDownloadRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	isMember, err := h.repo.IsMember(r.Context(), groupID, sess.NxID)
	if err != nil || !isMember {
		http.Error(w, "User is not an active member of this group", http.StatusForbidden)
		return
	}
	deleteNow, remaining, err := h.mailbox.RecordMediaDownload(strings.TrimSpace(req.ObjectID), sess.NxID)
	if err != nil {
		switch {
		case errors.Is(err, ErrMediaRefNotFound):
			http.Error(w, err.Error(), http.StatusNotFound)
		case errors.Is(err, ErrMailboxNotRecipient):
			http.Error(w, err.Error(), http.StatusForbidden)
		default:
			http.Error(w, err.Error(), http.StatusBadRequest)
		}
		return
	}
	expiresAt := int64(0)
	if ref := h.mailbox.GetMedia(strings.TrimSpace(req.ObjectID)); ref != nil {
		expiresAt = ref.ExpiresAt.UnixMilli()
	}
	if deleteNow {
		// Last eligible member downloaded: delete the encrypted R2 object right away. The metadata
		// row stays so re-downloads / late peers can still resolve verified vault holders via P2P.
		h.mailbox.MarkMediaBlobPurged(strings.TrimSpace(req.ObjectID))
		if h.mediaPurger != nil {
			h.mediaPurger(strings.TrimSpace(req.ObjectID))
		}
	}
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(GroupMediaDownloadResponse{
		ObjectID:           req.ObjectID,
		RemainingDownloads: remaining,
		DeleteNow:          deleteNow,
		ExpiresAt:          expiresAt,
	})
}

// handleGroupMediaSeeders resolves which group peers can serve a verified vault copy. It works both
// inside the 20-day R2 window and after the blob expired, so a late tap never depends on the original
// sender or admin being online.
func (h *Handler) handleGroupMediaSeeders(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	r.Body = http.MaxBytesReader(w, r.Body, 32*1024)
	var req GroupMediaSeedersRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	objectID := strings.TrimSpace(req.ObjectID)
	transferID := strings.TrimSpace(req.TransferID)
	if groupID == "" || (objectID == "" && transferID == "") {
		http.Error(w, "group_id and object_id (or transfer_id) are required", http.StatusBadRequest)
		return
	}
	isMember, err := h.repo.IsMember(r.Context(), groupID, sess.NxID)
	if err != nil || !isMember {
		http.Error(w, "User is not an active member of this group", http.StatusForbidden)
		return
	}
	var result *GroupMediaSeeders
	if objectID != "" {
		result, err = h.mailbox.MediaSeeders(groupID, objectID, sess.NxID)
	} else {
		result, err = h.mailbox.MediaSeedersByTransfer(groupID, transferID, sess.NxID)
	}
	if err != nil {
		http.Error(w, err.Error(), http.StatusNotFound)
		return
	}

	// Never advertise a member that already left or was kicked: they must not receive group P2P
	// requests. The sender is included only while still active.
	members, _ := h.repo.GetGroupMembers(r.Context(), groupID)
	active := make(map[string]bool, len(members))
	for _, member := range members {
		active[strings.TrimSpace(member)] = true
	}
	seeders := make([]string, 0, len(result.Seeders))
	for _, seeder := range result.Seeders {
		if active[seeder] {
			seeders = append(seeders, seeder)
		}
	}

	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(GroupMediaSeedersResponse{
		ObjectID:          result.ObjectID,
		GroupID:           result.GroupID,
		SHA256:            result.SHA256,
		SenderNxID:        result.SenderNxID,
		TransferID:        result.TransferID,
		Seeders:           seeders,
		ExpiresAt:         result.ExpiresAt.UnixMilli(),
		AvailableInBuffer: result.AvailableInBuffer,
	})
}

// handleHistoryStubs returns only sanitized, `<= 4 KB` descriptors for media shared before the
// caller's join time. No object URL, SHA-256 or CEK is ever included, and pre-join text is not
// returned at all (the mailbox never exposed it to non-recipients in the first place).
func (h *Handler) handleHistoryStubs(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	r.Body = http.MaxBytesReader(w, r.Body, 32*1024)
	var req GroupHistoryStubsRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	if groupID == "" || req.JoinedAt <= 0 {
		http.Error(w, "group_id and joined_at are required", http.StatusBadRequest)
		return
	}
	isMember, err := h.repo.IsMember(r.Context(), groupID, sess.NxID)
	if err != nil || !isMember {
		http.Error(w, "User is not an active member of this group", http.StatusForbidden)
		return
	}

	stubs := h.mailbox.PreJoinMediaStubs(groupID, time.UnixMilli(req.JoinedAt))
	if stubs == nil {
		stubs = []GroupHistoryStub{}
	}
	historyMode := HistoryModeHidden
	if rec, err := h.repo.GetGroup(r.Context(), groupID, sess.NxID); err == nil && rec != nil {
		historyMode = normalizeHistoryMode(rec.NewMemberHistoryMode)
	}
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(GroupHistoryStubsResponse{
		GroupID:              groupID,
		NewMemberHistoryMode: historyMode,
		Stubs:                stubs,
		Count:                len(stubs),
	})
}

func (h *Handler) handleUpdatePermissions(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req UpdatePermissionsRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	h.hydrateGovernance(r.Context(), strings.TrimSpace(req.GroupID))
	if !h.gov.RequireEpoch(strings.TrimSpace(req.GroupID), req.RoleEpoch) {
		http.Error(w, "stale role_epoch: refresh group state before changing permissions", http.StatusConflict)
		return
	}
	rec, err := h.repo.UpdatePermissions(r.Context(), sess.NxID, strings.TrimSpace(req.GroupID), req.SendPermission, req.ReplyPermission, req.NewMemberHistoryMode)
	if err != nil {
		switch {
		case errors.Is(err, ErrGroupNotFound):
			http.Error(w, err.Error(), http.StatusNotFound)
		case errors.Is(err, ErrUnauthorizedAction):
			http.Error(w, err.Error(), http.StatusForbidden)
		default:
			http.Error(w, err.Error(), http.StatusBadRequest)
		}
		return
	}
	// Scenario 12/15: every permission change advances the epoch so a demoted admin's stale offline
	// command is rejected instead of rewriting newer state.
	rec.RoleEpoch = h.gov.BumpEpoch(strings.TrimSpace(req.GroupID))
	h.persistGovernance(r.Context(), strings.TrimSpace(req.GroupID))

	if h.hub != nil {
		for _, m := range rec.Members {
			if m.MembershipState == StateActive && m.UserNxID != sess.NxID {
				h.hub.BroadcastEventToNxID(m.UserNxID, "GROUP_UPDATED", cloneGroupForViewer(rec, m.UserNxID))
			}
		}
	}

	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(rec)
}

func (h *Handler) handleUpdateInfo(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req UpdateGroupInfoRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	rec, err := h.repo.UpdateInfo(r.Context(), sess.NxID, strings.TrimSpace(req.GroupID), req.Title, req.Description, req.AvatarUrl)
	if err != nil {
		switch {
		case errors.Is(err, ErrGroupNotFound):
			http.Error(w, err.Error(), http.StatusNotFound)
		case errors.Is(err, ErrUnauthorizedAction):
			http.Error(w, err.Error(), http.StatusForbidden)
		default:
			http.Error(w, err.Error(), http.StatusBadRequest)
		}
		return
	}

	if h.hub != nil {
		for _, m := range rec.Members {
			if m.MembershipState == StateActive && m.UserNxID != sess.NxID {
				h.hub.BroadcastEventToNxID(m.UserNxID, "GROUP_UPDATED", cloneGroupForViewer(rec, m.UserNxID))
			}
		}
	}

	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(rec)
}

// handleGroupPersona lets a member set, clear or read per-group nicknames. The global
// NEXA profile and phone number are never touched.
func (h *Handler) handleGroupPersona(w http.ResponseWriter, r *http.Request) {
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	groupID := strings.TrimSpace(r.PathValue("groupId"))
	if groupID == "" {
		http.Error(w, "group id is required", http.StatusBadRequest)
		return
	}
	if h.persona == nil {
		http.Error(w, "persona store unavailable", http.StatusServiceUnavailable)
		return
	}
	isMember, err := h.repo.IsMember(r.Context(), groupID, sess.NxID)
	if err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	if !isMember {
		http.Error(w, "not a group member", http.StatusForbidden)
		return
	}

	switch r.Method {
	case http.MethodGet:
		personas, err := h.persona.List(r.Context(), groupID)
		if err != nil {
			http.Error(w, err.Error(), http.StatusInternalServerError)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(map[string]interface{}{
			"group_id": groupID,
			"personas": personas,
		})
	case http.MethodPatch, http.MethodPut:
		var req struct {
			Nickname string `json:"nickname"`
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			http.Error(w, "Invalid JSON body", http.StatusBadRequest)
			return
		}
		record, err := h.persona.Set(r.Context(), groupID, sess.NxID, req.Nickname)
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		if h.hub != nil {
			if members, memberErr := h.repo.GetGroupMembers(r.Context(), groupID); memberErr == nil {
				payload := map[string]interface{}{
					"group_id":   groupID,
					"user_nx_id": sess.NxID,
					"nickname":   record.Nickname,
				}
				for _, memberNxID := range members {
					h.hub.BroadcastEventToNxID(memberNxID, "GROUP_PERSONA_UPDATED", payload)
				}
			}
		}
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(record)
	default:
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
	}
}

// Reaction handling: add/remove emoji reactions on messages.
func (h *Handler) handleReaction(w http.ResponseWriter, r *http.Request) {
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
		MessageID string `json:"message_id"`
		Reaction  string `json:"reaction"`
		Action    string `json:"action"` // "add" or "remove"
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	if req.MessageID == "" || req.Reaction == "" || req.Action == "" {
		http.Error(w, "message_id, reaction and action are required", http.StatusBadRequest)
		return
	}
	if req.Action != "add" && req.Action != "remove" {
		http.Error(w, "action must be add or remove", http.StatusBadRequest)
		return
	}

	// Upsert or delete the reaction in the message_reactions table.
	if req.Action == "add" {
		reactionID, _ := uuid.NewUUID()
		err := h.identityRepo.UpsertReaction(context.Background(), identity.MessageReactionEntity{
			ReactionID: reactionID.String(),
			MessageID:  req.MessageID,
			UserNxID:   sess.NxID,
			Reaction:   req.Reaction,
			Timestamp:  time.Now().UnixMilli(),
		})
		if err != nil {
			http.Error(w, err.Error(), http.StatusInternalServerError)
			return
		}
	} else {
		err := h.identityRepo.DeleteReactionsByMessageAndUser(context.Background(), req.MessageID, sess.NxID)
		if err != nil {
			http.Error(w, err.Error(), http.StatusInternalServerError)
			return
		}
	}

	// Broadcast reaction change to group members
	if h.hub != nil {
		group, groupErr := h.repo.GetGroup(context.Background(), req.MessageID, "")
		if groupErr == nil && group != nil {
			for _, m := range group.Members {
				if m.MembershipState == StateActive {
					h.hub.BroadcastEventToNxID(m.UserNxID, "GROUP_REACTION_CHANGED", map[string]interface{}{
						"message_id": req.MessageID,
						"reaction":   req.Reaction,
						"user_nx_id": sess.NxID,
						"action":     req.Action,
					})
				}
			}
		}
	}

	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"message_id": req.MessageID,
		"reaction":   req.Reaction,
		"action":     req.Action,
	})
}

// IsAnonymousAdminForTyping checks whether a member has Anonymous Admin enabled for a group
// and returns the group's display title to mask their identity in live typing indicators.
func (h *Handler) IsAnonymousAdminForTyping(groupID, nxID string) (bool, string) {
	if h == nil || h.gov == nil || groupID == "" || nxID == "" {
		return false, ""
	}
	if !h.gov.RemainAnonymous(groupID, nxID) {
		return false, ""
	}
	groupTitle := "Group Admin"
	if h.repo != nil {
		if rec, err := h.repo.GetGroup(context.Background(), groupID, nxID); err == nil && rec != nil && strings.TrimSpace(rec.Title) != "" {
			groupTitle = strings.TrimSpace(rec.Title)
		}
	}
	return true, groupTitle
}
