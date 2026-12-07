package groups

import (
	"testing"
	"time"
)

func TestPromoteEarliestMemberWhenLastAdminLeaves(t *testing.T) {
	members := []GovernanceMember{
		{NxID: "NX-ADMIN", Role: RoleAdmin, JoinedAt: 10, Active: true, IsFounder: true},
		{NxID: "NX-CAROL", Role: RoleMember, JoinedAt: 40, Active: true},
		{NxID: "NX-BOB", Role: RoleMember, JoinedAt: 20, Active: true},
		{NxID: "NX-LEFT", Role: RoleMember, JoinedAt: 5, Active: false},
	}

	promoted := PromoteEarliestMemberOnLastAdminLeave(members, "NX-ADMIN")
	if promoted != "NX-BOB" {
		t.Fatalf("expected earliest active member NX-BOB to be promoted, got %q", promoted)
	}

	// A second admin still present -> nobody is promoted.
	members[1].Role = RoleAdmin
	if promoted := PromoteEarliestMemberOnLastAdminLeave(members, "NX-ADMIN"); promoted != "" {
		t.Fatalf("expected no promotion while another admin remains, got %q", promoted)
	}
}

func TestPromoteEarliestMemberTieBreaksDeterministically(t *testing.T) {
	members := []GovernanceMember{
		{NxID: "NX-ZED", Role: RoleMember, JoinedAt: 30, Active: true},
		{NxID: "NX-AMY", Role: RoleMember, JoinedAt: 30, Active: true},
	}
	if got := PromoteEarliestMemberOnLastAdminLeave(members, "NX-ADMIN"); got != "NX-AMY" {
		t.Fatalf("expected deterministic tie-break to NX-AMY, got %q", got)
	}
}

func TestFounderCannotBeDemotedOrRemovedByAnotherAdmin(t *testing.T) {
	founder := GovernanceMember{NxID: "NX-FOUNDER", Role: RoleAdmin, Active: true, IsFounder: true}
	admin := GovernanceMember{NxID: "NX-ADMIN2", Role: RoleAdmin, Active: true}
	member := GovernanceMember{NxID: "NX-MEMBER", Role: RoleMember, Active: true}

	if d := CanMutateRole(admin, founder, false); d.Allowed || !d.FounderBlocked {
		t.Fatalf("a non-founder admin must not demote the founder: %+v", d)
	}
	if d := CanMutateRole(admin, member, false); !d.Allowed {
		t.Fatalf("admins may promote members: %+v", d)
	}
	if d := CanMutateRole(member, admin, false); d.Allowed {
		t.Fatalf("a plain member must not change roles: %+v", d)
	}
	if d := CanMutateRole(founder, founder, true); !d.Allowed || d.Reason != "SELF_LEAVE" {
		t.Fatalf("the founder may always leave voluntarily: %+v", d)
	}
}

func TestRoleEpochRejectsStaleAdminActions(t *testing.T) {
	current := NextRoleEpoch(4)
	if current != 5 {
		t.Fatalf("expected epoch 5, got %d", current)
	}
	if ShouldApplyRoleEpoch(4, current) {
		t.Fatal("a stale (offline demoted) admin action must be rejected")
	}
	if !ShouldApplyRoleEpoch(current, current-1) {
		t.Fatal("a newer epoch must be applied")
	}
	if NextRoleEpoch(-1) != 1 {
		t.Fatal("epochs must start at 1 for a fresh group")
	}
}

func TestInviteTokenRotationInvalidatesOldLink(t *testing.T) {
	oldToken, err := RotateInviteToken()
	if err != nil {
		t.Fatalf("RotateInviteToken: %v", err)
	}
	newToken, err := RotateInviteToken()
	if err != nil {
		t.Fatalf("RotateInviteToken: %v", err)
	}
	if oldToken == newToken {
		t.Fatal("rotation must produce a different token")
	}
	if InviteTokenValid(newToken, oldToken) {
		t.Fatal("the leaked (old) invite token must stop working after a reset")
	}
	if !InviteTokenValid(newToken, newToken) {
		t.Fatal("the current invite token must validate")
	}
	if InviteTokenValid("", "") {
		t.Fatal("blank tokens never validate")
	}
}

func TestRejoinedMemberGetsFreshHistoryFloor(t *testing.T) {
	now := time.Now()
	floor := NewJoinerHistoryFloor(now)
	if floor != now.UnixMilli() {
		t.Fatalf("expected fresh join floor %d, got %d", now.UnixMilli(), floor)
	}
	if floor <= 0 {
		t.Fatal("join floor must be a real timestamp so pre-gap media stays stubbed")
	}
}
