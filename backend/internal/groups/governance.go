package groups

import (
	"crypto/rand"
	"encoding/hex"
	"sort"
	"strings"
	"time"
)

// Group governance edge cases (#11, #12, #15, #16 of the advanced list).
//
// The pure decision logic lives here so it is unit-testable without Redis/DB: the hub only plumbs
// state in and applies the returned decisions.

// GovernanceMember is the minimal member view needed to keep a group from becoming headless.
type GovernanceMember struct {
	NxID      string
	Role      string
	JoinedAt  int64
	Active    bool
	IsFounder bool
}

// RoleDecision explains what a role mutation must do.
type RoleDecision struct {
	Allowed        bool
	Reason         string
	PromoteNxID    string
	NewRoleEpoch   int64
	FounderBlocked bool
}

// NextRoleEpoch returns the monotonically increasing epoch for a role/permission change.
func NextRoleEpoch(current int64) int64 {
	if current < 0 {
		return 1
	}
	return current + 1
}

// ShouldApplyRoleEpoch rejects stale offline admin actions (demoted admin replaying an old command).
func ShouldApplyRoleEpoch(incoming, current int64) bool {
	return incoming > current
}

// CanMutateRole applies founder protection (#25) and self-service rules.
//
//   - the founder can never be demoted or removed by another admin
//   - an admin can demote another admin, but not themselves in the same action as a founder change
//   - removing/demoting requires ADMIN
func CanMutateRole(actor GovernanceMember, target GovernanceMember, removing bool) RoleDecision {
	if !actor.Active || !strings.EqualFold(actor.Role, RoleAdmin) {
		return RoleDecision{Allowed: false, Reason: "ACTOR_NOT_ADMIN"}
	}
	if target.IsFounder && actor.NxID != target.NxID {
		return RoleDecision{Allowed: false, Reason: "FOUNDER_PROTECTED", FounderBlocked: true}
	}
	if actor.NxID == target.NxID && removing {
		return RoleDecision{Allowed: true, Reason: "SELF_LEAVE"}
	}
	return RoleDecision{Allowed: true}
}

// PromoteEarliestMemberOnLastAdminLeave implements #11: a group must never be headless.
// It returns the NX-ID that should be promoted, or "" when another admin remains.
func PromoteEarliestMemberOnLastAdminLeave(members []GovernanceMember, departingNxID string) string {
	remainingAdmins := 0
	candidates := make([]GovernanceMember, 0, len(members))
	for _, m := range members {
		if !m.Active || m.NxID == departingNxID {
			continue
		}
		if strings.EqualFold(m.Role, RoleAdmin) {
			remainingAdmins++
		}
		candidates = append(candidates, m)
	}
	if remainingAdmins > 0 || len(candidates) == 0 {
		return ""
	}
	// Earliest joined wins; NX-ID breaks ties deterministically so every node promotes the same one.
	sort.SliceStable(candidates, func(i, j int) bool {
		if candidates[i].JoinedAt == candidates[j].JoinedAt {
			return candidates[i].NxID < candidates[j].NxID
		}
		return candidates[i].JoinedAt < candidates[j].JoinedAt
	})
	return candidates[0].NxID
}

// RotateInviteToken replaces a leaked invite token (#13). The caller persists the new value; the old
// token stops validating immediately because membership only ever compares against the stored one.
func RotateInviteToken() (string, error) {
	buf := make([]byte, 18)
	if _, err := rand.Read(buf); err != nil {
		return "", err
	}
	return "inv_" + hex.EncodeToString(buf), nil
}

// InviteTokenValid compares the presented token against the current one in constant time.
func InviteTokenValid(currentToken, presentedToken string) bool {
	currentToken = strings.TrimSpace(currentToken)
	presentedToken = strings.TrimSpace(presentedToken)
	if currentToken == "" || presentedToken == "" {
		return false
	}
	if len(currentToken) != len(presentedToken) {
		return false
	}
	var diff byte
	for i := 0; i < len(currentToken); i++ {
		diff |= currentToken[i] ^ presentedToken[i]
	}
	return diff == 0
}

// NewJoinerHistoryFloor implements #14: a re-added member is treated as a brand-new joiner.
func NewJoinerHistoryFloor(now time.Time) int64 {
	return now.UnixMilli()
}

// JoinDecision is the outcome of a join-by-invite request.
type JoinDecision string

const (
	// JoinRejected means the invite token is wrong or the group is full.
	JoinRejected JoinDecision = "REJECTED"
	// JoinAlreadyMember means the caller is already an active member (idempotent retry).
	JoinAlreadyMember JoinDecision = "ALREADY_MEMBER"
	// JoinPendingApproval means the join was queued until an admin approves it.
	JoinPendingApproval JoinDecision = "PENDING_APPROVAL"
	// JoinAdmitted means the member is active immediately.
	JoinAdmitted JoinDecision = "ADMITTED"
)

// DecideJoin is the pure join-by-invite decision used by the handler: no state mutation, so the
// invite/approval rules stay unit-testable without Redis or Postgres.
func DecideJoin(tokenValid, alreadyMember, requiresApproval, atLimit bool) JoinDecision {
	switch {
	case !tokenValid:
		return JoinRejected
	case alreadyMember:
		return JoinAlreadyMember
	case atLimit:
		return JoinRejected
	case requiresApproval:
		return JoinPendingApproval
	default:
		return JoinAdmitted
	}
}
