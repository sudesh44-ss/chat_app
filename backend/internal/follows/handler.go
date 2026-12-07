package follows

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"strconv"
	"strings"
	"time"

	"nexa/wire/internal/identity"
)

type HubBroadcaster interface {
	BroadcastEventToNxID(nxId string, eventType string, payload interface{})
}

type ConnectionRemover interface {
	RemoveConnection(ctx context.Context, userNxID, targetNxID string) error
}

type Handler struct {
	repo         FollowRepository
	identityRepo identity.IdentityRepository
	hub          HubBroadcaster
	connRemover  ConnectionRemover
}

func NewHandler(repo FollowRepository, identityRepo identity.IdentityRepository, hub HubBroadcaster) *Handler {
	return &Handler{
		repo:         repo,
		identityRepo: identityRepo,
		hub:          hub,
	}
}

func (h *Handler) SetConnectionRemover(cr ConnectionRemover) {
	h.connRemover = cr
}

func (h *Handler) RegisterRoutes(mux *http.ServeMux) {
	mux.HandleFunc("/api/v1/users/", h.handleUserSubroute)
	mux.HandleFunc("/api/v1/users/privacy/follow-policy", h.handleFollowPolicy)
	mux.HandleFunc("/api/v1/follows/requests/incoming", h.handleIncomingRequests)
	mux.HandleFunc("/api/v1/follows/requests/accept", h.handleAcceptRequest)
	mux.HandleFunc("/api/v1/follows/requests/reject", h.handleRejectRequest)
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
	if sess.ExpiresAt > 0 && time.Now().UnixMilli() > sess.ExpiresAt {
		return nil, errors.New("session expired")
	}
	return sess, nil
}

func (h *Handler) resolveActorProfile(nxID string) (name, avatar string) {
	name = nxID
	if h.identityRepo != nil {
		if acc, ok := h.identityRepo.GetAccountByNxID(nxID); ok && acc != nil {
			if strings.TrimSpace(acc.ProfileName) != "" {
				name = strings.TrimSpace(acc.ProfileName)
			}
			avatar = acc.AvatarUrl
		}
	}
	return
}

func (h *Handler) handleUserSubroute(w http.ResponseWriter, r *http.Request) {
	trimmed := strings.TrimPrefix(r.URL.Path, "/api/v1/users/")
	parts := strings.Split(strings.Trim(trimmed, "/"), "/")
	if len(parts) != 2 || parts[0] == "" {
		http.NotFound(w, r)
		return
	}
	targetNxID := strings.TrimSpace(parts[0])
	action := parts[1]

	switch action {
	case "follow":
		switch r.Method {
		case http.MethodPost:
			h.handleFollow(w, r, targetNxID)
		case http.MethodDelete:
			h.handleUnfollow(w, r, targetNxID)
		default:
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		}
	case "follow-stats":
		if r.Method != http.MethodGet {
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
			return
		}
		h.handleGetStats(w, r, targetNxID)
	case "followers":
		if r.Method != http.MethodGet {
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
			return
		}
		h.handleListFollowers(w, r, targetNxID)
	case "following":
		if r.Method != http.MethodGet {
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
			return
		}
		h.handleListFollowing(w, r, targetNxID)
	default:
		http.NotFound(w, r)
	}
}

func (h *Handler) handleFollow(w http.ResponseWriter, r *http.Request, targetNxID string) {
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}

	stats, status, err := h.repo.Follow(r.Context(), sess.NxID, targetNxID)
	if err != nil {
		writeFollowError(w, err)
		return
	}

	if h.hub != nil {
		actorName, actorAvatar := h.resolveActorProfile(sess.NxID)
		now := time.Now().UnixMilli()
		if status == FollowStatusPendingApproval {
			h.hub.BroadcastEventToNxID(targetNxID, "FOLLOW_REQUEST_RECEIVED", map[string]interface{}{
				"follower_nx_id": sess.NxID,
				"display_name":   actorName,
				"avatar_url":     actorAvatar,
				"status":         string(status),
				"created_at":     now,
			})
		} else {
			h.hub.BroadcastEventToNxID(targetNxID, "FOLLOW_CREATED", map[string]interface{}{
				"follower_nx_id": sess.NxID,
				"display_name":   actorName,
				"avatar_url":     actorAvatar,
				"is_mutual":      stats.IsMutual,
				"status":         string(status),
				"created_at":     now,
			})
		}
	}

	writeJSON(w, http.StatusOK, map[string]interface{}{
		"status":    string(status),
		"is_mutual": stats.IsMutual,
		"stats":     stats,
	})
}

func (h *Handler) handleUnfollow(w http.ResponseWriter, r *http.Request, targetNxID string) {
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}

	stats, err := h.repo.Unfollow(r.Context(), sess.NxID, targetNxID)
	if err != nil {
		writeFollowError(w, err)
		return
	}

	if h.connRemover != nil {
		_ = h.connRemover.RemoveConnection(r.Context(), sess.NxID, targetNxID)
	}

	if h.hub != nil {
		h.hub.BroadcastEventToNxID(targetNxID, "FOLLOW_REMOVED", map[string]interface{}{
			"follower_nx_id": sess.NxID,
		})
	}

	writeJSON(w, http.StatusOK, map[string]interface{}{
		"status": "UNFOLLOWED",
		"stats":  stats,
	})
}

func (h *Handler) handleGetStats(w http.ResponseWriter, r *http.Request, targetNxID string) {
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	stats, err := h.repo.GetFollowStats(r.Context(), sess.NxID, targetNxID)
	if err != nil {
		writeFollowError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, stats)
}

func (h *Handler) handleListFollowers(w http.ResponseWriter, r *http.Request, targetNxID string) {
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	limit, offset := parsePagination(r)
	users, err := h.repo.ListFollowers(r.Context(), sess.NxID, targetNxID, limit, offset)
	if err != nil {
		writeFollowError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]interface{}{
		"users": users,
		"total": len(users),
	})
}

func (h *Handler) handleListFollowing(w http.ResponseWriter, r *http.Request, targetNxID string) {
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	limit, offset := parsePagination(r)
	users, err := h.repo.ListFollowing(r.Context(), sess.NxID, targetNxID, limit, offset)
	if err != nil {
		writeFollowError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]interface{}{
		"users": users,
		"total": len(users),
	})
}

func (h *Handler) handleIncomingRequests(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	limit, offset := parsePagination(r)
	reqs, err := h.repo.ListIncomingFollowRequests(r.Context(), sess.NxID, limit, offset)
	if err != nil {
		writeFollowError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]interface{}{
		"requests": reqs,
		"total":    len(reqs),
	})
}

func (h *Handler) handleAcceptRequest(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var body struct {
		FollowerNxID string `json:"follower_nx_id"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil || strings.TrimSpace(body.FollowerNxID) == "" {
		http.Error(w, "follower_nx_id is required", http.StatusBadRequest)
		return
	}
	followerNxID := strings.TrimSpace(body.FollowerNxID)
	stats, err := h.repo.AcceptFollowRequest(r.Context(), sess.NxID, followerNxID)
	if err != nil {
		writeFollowError(w, err)
		return
	}
	if h.hub != nil {
		targetName, targetAvatar := h.resolveActorProfile(sess.NxID)
		h.hub.BroadcastEventToNxID(followerNxID, "FOLLOW_REQUEST_ACCEPTED", map[string]interface{}{
			"following_nx_id": sess.NxID,
			"display_name":    targetName,
			"avatar_url":      targetAvatar,
			"is_mutual":       stats.IsMutual,
			"created_at":      time.Now().UnixMilli(),
		})
	}
	writeJSON(w, http.StatusOK, map[string]interface{}{
		"status": "ACTIVE",
		"stats":  stats,
	})
}

func (h *Handler) handleRejectRequest(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var body struct {
		FollowerNxID string `json:"follower_nx_id"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil || strings.TrimSpace(body.FollowerNxID) == "" {
		http.Error(w, "follower_nx_id is required", http.StatusBadRequest)
		return
	}
	if err := h.repo.RejectFollowRequest(r.Context(), sess.NxID, strings.TrimSpace(body.FollowerNxID)); err != nil {
		writeFollowError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]string{"status": "REJECTED"})
}

func (h *Handler) handleFollowPolicy(w http.ResponseWriter, r *http.Request) {
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	switch r.Method {
	case http.MethodGet:
		p, err := h.repo.GetFollowPolicy(r.Context(), sess.NxID)
		if err != nil {
			http.Error(w, "Internal server error", http.StatusInternalServerError)
			return
		}
		writeJSON(w, http.StatusOK, map[string]string{"follow_policy": string(p)})
	case http.MethodPost, http.MethodPut:
		var body struct {
			FollowPolicy string `json:"follow_policy"`
		}
		if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
			http.Error(w, "Invalid request body", http.StatusBadRequest)
			return
		}
		policy, ok := ParseFollowPolicy(body.FollowPolicy)
		if !ok {
			http.Error(w, "Invalid follow_policy value", http.StatusBadRequest)
			return
		}
		if err := h.repo.SetFollowPolicy(r.Context(), sess.NxID, policy); err != nil {
			writeFollowError(w, err)
			return
		}
		writeJSON(w, http.StatusOK, map[string]string{"follow_policy": string(policy)})
	default:
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
	}
}

func parsePagination(r *http.Request) (int, int) {
	limit := 50
	offset := 0
	if raw := r.URL.Query().Get("limit"); raw != "" {
		if parsed, err := strconv.Atoi(raw); err == nil && parsed > 0 && parsed <= 100 {
			limit = parsed
		}
	}
	if raw := r.URL.Query().Get("offset"); raw != "" {
		if parsed, err := strconv.Atoi(raw); err == nil && parsed >= 0 {
			offset = parsed
		}
	}
	return limit, offset
}

func writeFollowError(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, ErrSelfFollow), errors.Is(err, ErrInvalidNxID), errors.Is(err, ErrInvalidPolicy):
		http.Error(w, err.Error(), http.StatusBadRequest)
	case errors.Is(err, ErrUserNotFound), errors.Is(err, ErrRequestNotFound):
		http.Error(w, err.Error(), http.StatusNotFound)
	case errors.Is(err, ErrBlockedByUser), errors.Is(err, ErrFollowNotAllowed):
		http.Error(w, err.Error(), http.StatusForbidden)
	default:
		http.Error(w, "Internal server error", http.StatusInternalServerError)
	}
}

func writeJSON(w http.ResponseWriter, code int, v interface{}) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}
