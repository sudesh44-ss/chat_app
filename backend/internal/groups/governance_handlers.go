package groups

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"strings"
	"time"
)

// promoteIfHeadless returns the member that must become ADMIN (empty when an admin still remains)
// together with the new role epoch. Scenario 11.
func (h *Handler) promoteIfHeadless(ctx context.Context, groupID string) (string, int64) {
	members, err := h.repo.GetGroupMembers(ctx, groupID)
	if err != nil || len(members) == 0 {
		return "", h.gov.Epoch(groupID)
	}
	govMembers := make([]GovernanceMember, 0, len(members))
	for index, id := range members {
		role, roleErr := h.repo.GetMemberRole(ctx, groupID, id)
		if roleErr != nil {
			continue
		}
		govMembers = append(govMembers, GovernanceMember{
			NxID:     id,
			Role:     role,
			JoinedAt: int64(index), // GetGroupMembers preserves join order
			Active:   true,
		})
	}
	promoted := PromoteEarliestMemberOnLastAdminLeave(govMembers, "")
	if promoted == "" {
		return "", h.gov.Epoch(groupID)
	}
	if err := h.repo.AddMember(ctx, groupID, promoted, RoleAdmin); err != nil {
		return "", h.gov.Epoch(groupID)
	}
	epoch := h.gov.BumpEpoch(groupID)
	h.persistGovernance(ctx, groupID)
	return promoted, epoch
}

func (h *Handler) requireAdmin(ctx context.Context, groupID, nxID string) bool {
	role, err := h.repo.GetMemberRole(ctx, groupID, nxID)
	if err != nil {
		return false
	}
	return strings.EqualFold(role, RoleAdmin)
}

func (h *Handler) broadcastToMembers(ctx context.Context, groupID, eventType string, payload map[string]interface{}) {
	if h.hub == nil {
		return
	}
	members, err := h.repo.GetGroupMembers(ctx, groupID)
	if err != nil {
		return
	}
	for _, member := range members {
		if member == "" {
			continue
		}
		h.hub.BroadcastEventToNxID(member, eventType, payload)
	}
}

// handleInviteReset revokes a leaked invite link (scenario 13).
func (h *Handler) handleInviteReset(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req InviteResetRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	if groupID == "" {
		http.Error(w, "group_id is required", http.StatusBadRequest)
		return
	}
	if !h.requireAdmin(r.Context(), groupID, sess.NxID) {
		http.Error(w, ErrUnauthorizedAction.Error(), http.StatusForbidden)
		return
	}
	h.hydrateGovernance(r.Context(), groupID)
	if !h.gov.RequireEpoch(groupID, req.RoleEpoch) {
		http.Error(w, "stale role_epoch: refresh group state before resetting the invite link", http.StatusConflict)
		return
	}
	token, err := RotateInviteToken()
	if err != nil {
		http.Error(w, "Failed to rotate invite token", http.StatusInternalServerError)
		return
	}
	h.gov.SetInvite(groupID, token)
	epoch := h.gov.BumpEpoch(groupID)
	h.persistGovernance(r.Context(), groupID)
	h.broadcastToMembers(r.Context(), groupID, "GROUP_INVITE_ROTATED", map[string]interface{}{
		"group_id":   groupID,
		"role_epoch": epoch,
	})
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"group_id":     groupID,
		"invite_token": token,
		"role_epoch":   epoch,
	})
}

// handleInviteApprovalSettings toggles the "Approve New Members" gate.
func (h *Handler) handleInviteApprovalSettings(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req InviteApprovalSettingsRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	if !h.requireAdmin(r.Context(), groupID, sess.NxID) {
		http.Error(w, ErrUnauthorizedAction.Error(), http.StatusForbidden)
		return
	}
	h.hydrateGovernance(r.Context(), groupID)
	if !h.gov.RequireEpoch(groupID, req.RoleEpoch) {
		http.Error(w, "stale role_epoch", http.StatusConflict)
		return
	}
	h.gov.SetRequiresApproval(groupID, req.ApproveNewMembers)
	epoch := h.gov.BumpEpoch(groupID)
	h.persistGovernance(r.Context(), groupID)
	h.broadcastToMembers(r.Context(), groupID, "GROUP_INVITE_APPROVAL_CHANGED", map[string]interface{}{
		"group_id":            groupID,
		"approve_new_members": req.ApproveNewMembers,
		"role_epoch":          epoch,
	})
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"group_id":            groupID,
		"approve_new_members": req.ApproveNewMembers,
		"role_epoch":          epoch,
		"pending_joins":       h.gov.PendingJoins(groupID),
	})
}

// handleInviteApprove admits waiting joiners. They only receive Sender Keys after this succeeds.
func (h *Handler) handleInviteApprove(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req InviteApproveRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	if !h.requireAdmin(r.Context(), groupID, sess.NxID) {
		http.Error(w, ErrUnauthorizedAction.Error(), http.StatusForbidden)
		return
	}
	h.hydrateGovernance(r.Context(), groupID)
	if !h.gov.RequireEpoch(groupID, req.RoleEpoch) {
		http.Error(w, "stale role_epoch", http.StatusConflict)
		return
	}
	approved := make([]string, 0, len(req.MemberNxIDs))
	for _, raw := range req.MemberNxIDs {
		nxID := strings.TrimSpace(raw)
		if nxID == "" {
			continue
		}
		if err := h.repo.AddMember(r.Context(), groupID, nxID, RoleMember); err != nil {
			continue
		}
		h.gov.RemovePending(groupID, nxID)
		approved = append(approved, nxID)
	}
	epoch := h.gov.BumpEpoch(groupID)
	h.persistGovernance(r.Context(), groupID)
	for _, nxID := range approved {
		if h.hub == nil {
			continue
		}
		// The approved member only gets Sender Keys once the group record (and its roster) arrives.
		if rec, getErr := h.repo.GetGroup(r.Context(), groupID, nxID); getErr == nil && rec != nil {
			h.hub.BroadcastEventToNxID(nxID, "ADDED_TO_GROUP", cloneGroupForViewer(rec, nxID))
		}
		h.hub.BroadcastEventToNxID(nxID, "GROUP_JOIN_APPROVED", map[string]interface{}{
			"group_id":   groupID,
			"role_epoch": epoch,
		})
	}
	h.broadcastToMembers(r.Context(), groupID, "GROUP_MEMBERS_APPROVED", map[string]interface{}{
		"group_id":      groupID,
		"member_nx_ids": approved,
		"role_epoch":    epoch,
	})
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"group_id":      groupID,
		"approved":      approved,
		"pending_joins": h.gov.PendingJoins(groupID),
		"role_epoch":    epoch,
	})
}

// handleInviteDecline drops waiting joiners from the approval queue without admitting them, so no
// Sender Keys are ever distributed for a declined request.
func (h *Handler) handleInviteDecline(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	r.Body = http.MaxBytesReader(w, r.Body, 8*1024)
	var req InviteDeclineRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	if groupID == "" {
		http.Error(w, "group_id is required", http.StatusBadRequest)
		return
	}
	if !h.requireAdmin(r.Context(), groupID, sess.NxID) {
		http.Error(w, ErrUnauthorizedAction.Error(), http.StatusForbidden)
		return
	}
	h.hydrateGovernance(r.Context(), groupID)
	if !h.gov.RequireEpoch(groupID, req.RoleEpoch) {
		http.Error(w, "stale role_epoch", http.StatusConflict)
		return
	}
	declined := make([]string, 0, len(req.MemberNxIDs))
	for _, raw := range req.MemberNxIDs {
		nxID := strings.TrimSpace(raw)
		if nxID == "" {
			continue
		}
		h.gov.RemovePending(groupID, nxID)
		declined = append(declined, nxID)
	}
	h.persistGovernance(r.Context(), groupID)
	for _, nxID := range declined {
		if h.hub == nil {
			continue
		}
		h.hub.BroadcastEventToNxID(nxID, "GROUP_JOIN_DECLINED", map[string]interface{}{
			"group_id":   groupID,
			"role_epoch": h.gov.Epoch(groupID),
		})
	}
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"group_id":      groupID,
		"declined":      declined,
		"pending_joins": h.gov.PendingJoins(groupID),
		"role_epoch":    h.gov.Epoch(groupID),
	})
}

// broadcastToAdmins notifies every active admin of a group (used for pending join requests).
func (h *Handler) broadcastToAdmins(ctx context.Context, groupID, eventType string, payload map[string]interface{}) {
	if h.hub == nil {
		return
	}
	members, err := h.repo.GetGroupMembers(ctx, groupID)
	if err != nil {
		return
	}
	for _, member := range members {
		if member == "" {
			continue
		}
		if role, roleErr := h.repo.GetMemberRole(ctx, groupID, member); roleErr == nil && strings.EqualFold(role, RoleAdmin) {
			h.hub.BroadcastEventToNxID(member, eventType, payload)
		}
	}
}

// inviteTokenAccepts compares the presented invite token with the rotated one, falling back to the
// group's stored token while no rotation has happened.
func (h *Handler) inviteTokenAccepts(groupID, storedToken, presented string) bool {
	if current := h.gov.InviteToken(groupID); current != "" {
		return InviteTokenValid(current, presented)
	}
	return InviteTokenValid(storedToken, presented)
}

// handleJoinGroup is the only join path: it validates the invite token and either admits the caller,
// queues them for admin approval (`approve_new_members`), or rejects the request. Nothing in the
// client chooses its own role.
func (h *Handler) handleJoinGroup(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	r.Body = http.MaxBytesReader(w, r.Body, 8*1024)
	var req JoinGroupRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	if groupID == "" {
		http.Error(w, "group_id is required", http.StatusBadRequest)
		return
	}
	rec, err := h.repo.GetGroup(r.Context(), groupID, sess.NxID)
	if err != nil {
		http.Error(w, "Group not found", http.StatusNotFound)
		return
	}
	h.hydrateGovernance(r.Context(), groupID)

	tokenValid := h.inviteTokenAccepts(groupID, rec.InviteToken, strings.TrimSpace(req.InviteToken))
	isMember, _ := h.repo.IsMember(r.Context(), groupID, sess.NxID)
	members, _ := h.repo.GetGroupMembers(r.Context(), groupID)
	atLimit := len(members) >= MaxGroupMembers

	switch DecideJoin(tokenValid, isMember, h.gov.RequiresApproval(groupID), atLimit) {
	case JoinRejected:
		if tokenValid && atLimit {
			http.Error(w, ErrGroupMemberLimitHit.Error(), http.StatusConflict)
			return
		}
		// Never echo the expected token: the response must not be an oracle for guessing it.
		http.Error(w, "invalid invite link", http.StatusForbidden)
		return
	case JoinAlreadyMember:
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(map[string]interface{}{
			"status": "ALREADY_MEMBER",
			"group":  h.governRecord(r.Context(), rec, sess.NxID),
		})
		return
	case JoinPendingApproval:
		h.gov.AddPending(groupID, sess.NxID)
		h.broadcastToAdmins(r.Context(), groupID, "GROUP_JOIN_REQUESTED", map[string]interface{}{
			"group_id":     groupID,
			"member_nx_id": sess.NxID,
			"role_epoch":   h.gov.Epoch(groupID),
		})
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusAccepted)
		json.NewEncoder(w).Encode(map[string]interface{}{
			"status":         "PENDING_APPROVAL",
			"group_id":       groupID,
			"pending_joins":  h.gov.PendingJoins(groupID),
			"role_epoch":     h.gov.Epoch(groupID),
		})
		return
	}

	if err := h.repo.AddMember(r.Context(), groupID, sess.NxID, RoleMember); err != nil {
		http.Error(w, "Failed to join group", http.StatusInternalServerError)
		return
	}
	joined, getErr := h.repo.GetGroup(r.Context(), groupID, sess.NxID)
	if getErr != nil || joined == nil {
		joined = rec
	}
	if h.hub != nil {
		h.hub.BroadcastEventToNxID(sess.NxID, "ADDED_TO_GROUP", cloneGroupForViewer(joined, sess.NxID))
	}
	h.broadcastToMembers(r.Context(), groupID, "GROUP_MEMBER_JOINED", map[string]interface{}{
		"group_id":     groupID,
		"member_nx_id": sess.NxID,
		"role_epoch":   h.gov.Epoch(groupID),
	})
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"status": "ADMITTED",
		"group":  h.governRecord(r.Context(), joined, sess.NxID),
	})
}

// handleGroupReceipts stores O(1) per-member watermarks and answers exact counts (scenario 27).
func (h *Handler) handleGroupReceipts(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req GroupReceiptRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	h.hydrateGovernance(r.Context(), groupID)
	isMember, err := h.repo.IsMember(r.Context(), groupID, sess.NxID)
	if err != nil || !isMember {
		http.Error(w, "User is not an active member of this group", http.StatusForbidden)
		return
	}
	if req.Read {
		h.gov.MarkRead(groupID, sess.NxID, req.Seq)
	} else {
		h.gov.MarkDelivered(groupID, sess.NxID, req.Seq)
	}
	delivered, read := h.gov.ReceiptCounts(groupID, req.Seq)
	members, _ := h.repo.GetGroupMembers(r.Context(), groupID)
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(GroupReceiptResponse{
		GroupID:   groupID,
		Seq:       req.Seq,
		Delivered: delivered,
		ReadCount: read,
		Total:     len(members),
		RoleEpoch: h.gov.Epoch(groupID),
	})
}

// SlowModeOptions are the posting intervals the client offers, in seconds.
var SlowModeOptions = []int64{0, 30, 60, 300, 900, 3600}

// NormalizeSlowMode snaps any requested interval onto a supported value so a malformed request
// can never create an absurd (or zero-second) throttle.
func NormalizeSlowMode(seconds int64) int64 {
	if seconds <= 0 {
		return 0
	}
	if seconds > 3600 {
		return 3600
	}
	for _, option := range SlowModeOptions {
		if option > 0 && seconds <= option {
			return option
		}
	}
	return 3600
}

// handleSlowMode sets the per-member posting interval for a group. Admins are never throttled.
func (h *Handler) handleSlowMode(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req SlowModeRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	if !h.requireAdmin(r.Context(), groupID, sess.NxID) {
		http.Error(w, ErrUnauthorizedAction.Error(), http.StatusForbidden)
		return
	}
	h.hydrateGovernance(r.Context(), groupID)
	if !h.gov.RequireEpoch(groupID, req.RoleEpoch) {
		http.Error(w, "stale role_epoch: refresh group state before changing slow mode", http.StatusConflict)
		return
	}

	seconds := NormalizeSlowMode(req.SlowModeSeconds)
	h.gov.SetSlowMode(groupID, seconds)
	epoch := h.gov.BumpEpoch(groupID)
	h.persistGovernance(r.Context(), groupID)
	h.broadcastToMembers(r.Context(), groupID, "GROUP_SLOW_MODE_CHANGED", map[string]interface{}{
		"group_id":          groupID,
		"slow_mode_seconds": seconds,
		"role_epoch":        epoch,
	})

	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"group_id":          groupID,
		"slow_mode_seconds": seconds,
		"role_epoch":        epoch,
	})
}

// handleUpdateInfoPermission lets an admin choose who may edit the group title/about/avatar.
func (h *Handler) handleUpdateInfoPermission(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req UpdateInfoPermissionRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	if groupID == "" {
		http.Error(w, "group_id is required", http.StatusBadRequest)
		return
	}
	if !h.requireAdmin(r.Context(), groupID, sess.NxID) {
		http.Error(w, ErrUnauthorizedAction.Error(), http.StatusForbidden)
		return
	}
	h.hydrateGovernance(r.Context(), groupID)
	if !h.gov.RequireEpoch(groupID, req.RoleEpoch) {
		http.Error(w, "stale role_epoch: refresh group state before changing info permission", http.StatusConflict)
		return
	}

	permission := normalizeInfoPermission(req.InfoPermission)
	rec, err := h.repo.UpdateInfoPermission(r.Context(), sess.NxID, groupID, permission)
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
	// A permission change advances the epoch so a demoted admin's stale command cannot rewrite it.
	rec.RoleEpoch = h.gov.BumpEpoch(groupID)
	h.persistGovernance(r.Context(), groupID)
	h.broadcastToMembers(r.Context(), groupID, "GROUP_INFO_PERMISSION_CHANGED", map[string]interface{}{
		"group_id":        groupID,
		"info_permission": permission,
		"role_epoch":      rec.RoleEpoch,
	})

	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"group_id":        groupID,
		"info_permission": permission,
		"role_epoch":      rec.RoleEpoch,
	})
}

// handlePowerSettings lets admins toggle Forum Topics, hide/collapse service pills, or update /rules.
func (h *Handler) handlePowerSettings(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req UpdatePowerSettingsRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	if groupID == "" {
		http.Error(w, "group_id is required", http.StatusBadRequest)
		return
	}
	if !h.requireAdmin(r.Context(), groupID, sess.NxID) {
		http.Error(w, ErrUnauthorizedAction.Error(), http.StatusForbidden)
		return
	}
	h.hydrateGovernance(r.Context(), groupID)
	if !h.gov.RequireEpoch(groupID, req.RoleEpoch) {
		http.Error(w, "stale role_epoch", http.StatusConflict)
		return
	}

	h.gov.SetPowerSettings(groupID, req.TopicsEnabled, req.HideServiceMessages, req.RulesText)
	epoch := h.gov.BumpEpoch(groupID)
	topicsEnabled, hideService, rulesText := h.gov.PowerSettings(groupID)
	topics := h.gov.Topics(groupID)
	h.broadcastToMembers(r.Context(), groupID, "GROUP_POWER_SETTINGS_CHANGED", map[string]interface{}{
		"group_id":              groupID,
		"topics_enabled":        topicsEnabled,
		"hide_service_messages": hideService,
		"rules_text":            rulesText,
		"topics":                topics,
		"role_epoch":            epoch,
	})
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"group_id":              groupID,
		"topics_enabled":        topicsEnabled,
		"hide_service_messages": hideService,
		"rules_text":            rulesText,
		"topics":                topics,
		"role_epoch":            epoch,
	})
}

// handleCreateTopic creates a named sub-thread inside a Forum-enabled group.
func (h *Handler) handleCreateTopic(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req CreateTopicRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	title := strings.TrimSpace(req.Title)
	if groupID == "" || title == "" {
		http.Error(w, "group_id and title are required", http.StatusBadRequest)
		return
	}
	if !h.requireAdmin(r.Context(), groupID, sess.NxID) {
		http.Error(w, ErrUnauthorizedAction.Error(), http.StatusForbidden)
		return
	}
	topicID := strings.TrimSpace(req.TopicID)
	if topicID == "" {
		topicID = "topic_" + strings.ToLower(strings.ReplaceAll(title, " ", "_"))
	}
	icon := strings.TrimSpace(req.IconEmoji)
	if icon == "" {
		icon = "#"
	}
	topic := ForumTopic{
		TopicID:   topicID,
		Title:     title,
		IconEmoji: icon,
		CreatedAt: time.Now().UnixMilli(),
	}
	topics := h.gov.AddTopic(groupID, topic)
	epoch := h.gov.BumpEpoch(groupID)
	h.broadcastToMembers(r.Context(), groupID, "GROUP_TOPIC_CREATED", map[string]interface{}{
		"group_id":   groupID,
		"topic":      topic,
		"topics":     topics,
		"role_epoch": epoch,
	})
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"group_id":   groupID,
		"topic":      topic,
		"topics":     topics,
		"role_epoch": epoch,
	})
}

// handleAdminBadge allows the founder to assign Custom Admin Titles and admins to toggle Remain Anonymous.
func (h *Handler) handleAdminBadge(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req UpdateAdminBadgeRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	targetNxID := strings.TrimSpace(req.TargetNxID)
	if targetNxID == "" {
		targetNxID = sess.NxID
	}
	if groupID == "" {
		http.Error(w, "group_id is required", http.StatusBadRequest)
		return
	}
	rec, getErr := h.repo.GetGroup(r.Context(), groupID, sess.NxID)
	if getErr != nil || rec == nil {
		http.Error(w, ErrGroupNotFound.Error(), http.StatusNotFound)
		return
	}
	if !h.requireAdmin(r.Context(), groupID, sess.NxID) {
		http.Error(w, ErrUnauthorizedAction.Error(), http.StatusForbidden)
		return
	}
	if req.CustomTitle != nil {
		if rec.CreatorNxID != "" && rec.CreatorNxID != sess.NxID {
			http.Error(w, "only the group creator may assign custom admin titles", http.StatusForbidden)
			return
		}
		h.gov.SetCustomTitle(groupID, targetNxID, *req.CustomTitle)
	}
	if req.RemainAnonymous != nil {
		if targetNxID != sess.NxID && rec.CreatorNxID != sess.NxID {
			http.Error(w, "only the admin themselves or the creator can toggle remain_anonymous", http.StatusForbidden)
			return
		}
		h.gov.SetRemainAnonymous(groupID, targetNxID, *req.RemainAnonymous)
	}
	epoch := h.gov.BumpEpoch(groupID)
	customTitle := h.gov.CustomTitle(groupID, targetNxID)
	remainAnon := h.gov.RemainAnonymous(groupID, targetNxID)
	h.broadcastToMembers(r.Context(), groupID, "GROUP_ADMIN_BADGE_UPDATED", map[string]interface{}{
		"group_id":         groupID,
		"target_nx_id":     targetNxID,
		"custom_title":     customTitle,
		"remain_anonymous": remainAnon,
		"role_epoch":       epoch,
	})
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"group_id":         groupID,
		"target_nx_id":     targetNxID,
		"custom_title":     customTitle,
		"remain_anonymous": remainAnon,
		"role_epoch":       epoch,
	})
}

// handleRestrictMember applies granular non-destructive restrictions (1h / 24h / 7d / permanent).
func (h *Handler) handleRestrictMember(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req RestrictMemberRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	targetNxID := strings.TrimSpace(req.TargetNxID)
	if groupID == "" || targetNxID == "" {
		http.Error(w, "group_id and target_nx_id are required", http.StatusBadRequest)
		return
	}
	if !h.requireAdmin(r.Context(), groupID, sess.NxID) {
		http.Error(w, ErrUnauthorizedAction.Error(), http.StatusForbidden)
		return
	}
	rec, getErr := h.repo.GetGroup(r.Context(), groupID, sess.NxID)
	if getErr != nil || rec == nil {
		http.Error(w, ErrGroupNotFound.Error(), http.StatusNotFound)
		return
	}
	if rec.CreatorNxID == targetNxID {
		http.Error(w, "creator cannot be restricted", http.StatusForbidden)
		return
	}
	var restrictedUntil int64
	if req.DurationSeconds > 0 {
		restrictedUntil = time.Now().UnixMilli() + (req.DurationSeconds * 1000)
	}
	restriction := MemberRestriction{
		UserNxID:        targetNxID,
		CanSendText:     req.CanSendText,
		CanSendMedia:    req.CanSendMedia,
		CanSendLinks:    req.CanSendLinks,
		CanCreatePolls:  req.CanCreatePolls,
		RestrictedUntil: restrictedUntil,
	}
	h.gov.RestrictMember(groupID, restriction)
	epoch := h.gov.BumpEpoch(groupID)
	h.broadcastToMembers(r.Context(), groupID, "GROUP_MEMBER_RESTRICTED", map[string]interface{}{
		"group_id":    groupID,
		"restriction": restriction,
		"role_epoch":  epoch,
	})
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"group_id":    groupID,
		"restriction": restriction,
		"role_epoch":  epoch,
	})
}

// CanMemberSendText evaluates whether a non-admin member is currently blocked from posting text.
func (h *Handler) CanMemberSendText(ctx context.Context, groupID, nxID string, nowMs int64) bool {
	if h.requireAdmin(ctx, groupID, nxID) {
		return true
	}
	if r, restricted := h.gov.GetMemberRestriction(groupID, nxID, nowMs); restricted {
		return r.CanSendText
	}
	return true
}

func (h *Handler) handlePendingInvites(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	invites := h.gov.PendingInvitesForUser(sess.NxID)
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"pending_invites": invites,
	})
}

func (h *Handler) handleRespondInvite(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := h.authenticate(r)
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnauthorized)
		return
	}
	var req GroupInviteRespondRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, "Invalid JSON body", http.StatusBadRequest)
		return
	}
	groupID := strings.TrimSpace(req.GroupID)
	action := strings.ToUpper(strings.TrimSpace(req.Action))
	if groupID == "" || action == "" {
		http.Error(w, "group_id and action are required", http.StatusBadRequest)
		return
	}
	inv, found := h.gov.ConsumePendingInvite(sess.NxID, groupID)
	if !found {
		http.Error(w, "pending invite not found", http.StatusNotFound)
		return
	}
	if action == "ACCEPT" {
		if err := h.repo.AddMember(r.Context(), groupID, sess.NxID, RoleMember); err != nil {
			http.Error(w, err.Error(), http.StatusInternalServerError)
			return
		}
		rec, getErr := h.repo.GetGroup(r.Context(), groupID, sess.NxID)
		if getErr == nil && rec != nil {
			rec = h.governRecord(r.Context(), rec, sess.NxID)
			if h.hub != nil {
				h.broadcastToMembers(r.Context(), groupID, "GROUP_INVITE_ACCEPTED", map[string]interface{}{
					"group_id":     groupID,
					"member_nx_id": sess.NxID,
					"inviter":      inv.InviterNxID,
				})
			}
		}
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(map[string]interface{}{
			"group_id": groupID,
			"status":   "ACCEPTED",
			"group":    rec,
		})
		return
	}
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]interface{}{
		"group_id": groupID,
		"status":   action,
	})
}
