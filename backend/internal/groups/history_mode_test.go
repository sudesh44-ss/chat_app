package groups

import (
	"context"
	"encoding/json"
	"net/http"
	"testing"

	"nexa/wire/internal/identity"
)

// newHistoryModeFixture creates a group owned by Alice with Bob as a plain member.
func newHistoryModeFixture(t *testing.T) (*MemoryRepository, *identity.Store, string, string, string) {
	t.Helper()
	store, err := identity.NewStore(t.TempDir() + "/ident.json")
	if err != nil {
		t.Fatalf("identity store error: %v", err)
	}
	tokA := createUserSession(t, store, "NX-ALICE-01", "Alice")
	tokB := createUserSession(t, store, "NX-BOB-02", "Bob")
	repo := NewMemoryRepository(store)
	rec, err := repo.CreateGroup(context.Background(), "NX-ALICE-01", CreateGroupRequest{
		GroupID:     "GRP-HIST-001",
		Title:       "History Mode Group",
		MemberNxIDs: []string{"NX-BOB-02"},
	})
	if err != nil {
		t.Fatalf("create group failed: %v", err)
	}
	if rec.NewMemberHistoryMode != HistoryModeHidden {
		t.Fatalf("new group must default to HIDDEN, got %q", rec.NewMemberHistoryMode)
	}
	return repo, store, tokA, tokB, rec.GroupID
}

func TestNewMemberHistoryMode_DefaultsAndAdminOnlyToggle(t *testing.T) {
	repo, _, _, _, groupID := newHistoryModeFixture(t)
	ctx := context.Background()

	// Bob (member) cannot change the setting.
	if _, err := repo.UpdatePermissions(ctx, "NX-BOB-02", groupID, PermEveryone, PermEveryone, HistoryModeTextOnly); err != ErrUnauthorizedAction {
		t.Fatalf("expected ErrUnauthorizedAction for non-admin toggle, got %v", err)
	}
	rec, _ := repo.GetGroup(ctx, groupID, "NX-ALICE-01")
	if rec.NewMemberHistoryMode != HistoryModeHidden {
		t.Fatalf("non-admin toggle must not persist, got %q", rec.NewMemberHistoryMode)
	}

	// Alice (admin) enables TEXT_ONLY.
	rec, err := repo.UpdatePermissions(ctx, "NX-ALICE-01", groupID, PermEveryone, PermEveryone, HistoryModeTextOnly)
	if err != nil {
		t.Fatalf("admin toggle failed: %v", err)
	}
	if rec.NewMemberHistoryMode != HistoryModeTextOnly {
		t.Fatalf("expected TEXT_ONLY, got %q", rec.NewMemberHistoryMode)
	}
	rec, _ = repo.GetGroup(ctx, groupID, "NX-ALICE-01")
	if rec.NewMemberHistoryMode != HistoryModeTextOnly {
		t.Fatalf("expected TEXT_ONLY persisted, got %q", rec.NewMemberHistoryMode)
	}

	// Unknown values are rejected instead of being stored.
	if _, err := repo.UpdatePermissions(ctx, "NX-ALICE-01", groupID, PermEveryone, PermEveryone, "VISIBLE_TO_ALL"); err != ErrInvalidPermission {
		t.Fatalf("expected ErrInvalidPermission for unknown mode, got %v", err)
	}
	rec, _ = repo.GetGroup(ctx, groupID, "NX-ALICE-01")
	if rec.NewMemberHistoryMode != HistoryModeTextOnly {
		t.Fatalf("invalid mode must not overwrite TEXT_ONLY, got %q", rec.NewMemberHistoryMode)
	}

	// Admin can switch back to HIDDEN.
	rec, err = repo.UpdatePermissions(ctx, "NX-ALICE-01", groupID, PermEveryone, PermEveryone, HistoryModeHidden)
	if err != nil {
		t.Fatalf("admin toggle back to HIDDEN failed: %v", err)
	}
	if rec.NewMemberHistoryMode != HistoryModeHidden {
		t.Fatalf("expected HIDDEN, got %q", rec.NewMemberHistoryMode)
	}

	// An empty value (older client) leaves the current mode untouched.
	if _, err := repo.UpdatePermissions(ctx, "NX-ALICE-01", groupID, PermAdminsOnly, PermEveryone, ""); err != nil {
		t.Fatalf("empty mode update failed: %v", err)
	}
	rec, _ = repo.GetGroup(ctx, groupID, "NX-ALICE-01")
	if rec.NewMemberHistoryMode != HistoryModeHidden {
		t.Fatalf("empty mode must leave HIDDEN untouched, got %q", rec.NewMemberHistoryMode)
	}
}

func TestNewMemberHistoryMode_CreateGroupCanOptIntoTextOnly(t *testing.T) {
	store, err := identity.NewStore(t.TempDir() + "/ident.json")
	if err != nil {
		t.Fatalf("identity store error: %v", err)
	}
	_ = createUserSession(t, store, "NX-ALICE-01", "Alice")
	repo := NewMemoryRepository(store)
	rec, err := repo.CreateGroup(context.Background(), "NX-ALICE-01", CreateGroupRequest{
		GroupID:              "GRP-HIST-002",
		Title:                "Text Only Group",
		NewMemberHistoryMode: HistoryModeTextOnly,
	})
	if err != nil {
		t.Fatalf("create group failed: %v", err)
	}
	if rec.NewMemberHistoryMode != HistoryModeTextOnly {
		t.Fatalf("expected TEXT_ONLY at creation, got %q", rec.NewMemberHistoryMode)
	}
}

func TestNewMemberHistoryMode_HandlerPersistsBroadcastsAndReportsMode(t *testing.T) {
	repo, store, tokA, tokB, groupID := newHistoryModeFixture(t)
	hub := &spyHub{}
	handler := NewHandler(repo, store, hub)
	mux := http.NewServeMux()
	handler.RegisterRoutes(mux)

	// Non-admin Bob is rejected by the HTTP endpoint.
	bobResp := postJSON(t, mux, tokB, "/api/v1/groups/permissions", UpdatePermissionsRequest{
		GroupID:              groupID,
		SendPermission:       PermEveryone,
		ReplyPermission:      PermEveryone,
		NewMemberHistoryMode: HistoryModeTextOnly,
	})
	if bobResp.Code != http.StatusForbidden {
		t.Fatalf("expected 403 for non-admin, got %d", bobResp.Code)
	}

	// Admin Alice toggles TEXT_ONLY.
	aliceResp := postJSON(t, mux, tokA, "/api/v1/groups/permissions", UpdatePermissionsRequest{
		GroupID:              groupID,
		SendPermission:       PermEveryone,
		ReplyPermission:      PermEveryone,
		NewMemberHistoryMode: HistoryModeTextOnly,
	})
	if aliceResp.Code != http.StatusOK {
		t.Fatalf("expected 200 for admin, got %d (%s)", aliceResp.Code, aliceResp.Body.String())
	}
	var toggled GroupRecord
	if err := json.Unmarshal(aliceResp.Body.Bytes(), &toggled); err != nil {
		t.Fatalf("decode permissions response: %v", err)
	}
	if toggled.NewMemberHistoryMode != HistoryModeTextOnly {
		t.Fatalf("response must carry TEXT_ONLY, got %q", toggled.NewMemberHistoryMode)
	}

	// Bob receives the real-time GROUP_UPDATED broadcast with the new mode.
	foundMode := false
	for _, ev := range hub.events {
		if ev["type"] != "GROUP_UPDATED" || ev["nx_id"] != "NX-BOB-02" {
			continue
		}
		if rec, ok := ev["payload"].(*GroupRecord); ok && rec.NewMemberHistoryMode == HistoryModeTextOnly {
			foundMode = true
		}
	}
	if !foundMode {
		t.Fatalf("expected GROUP_UPDATED with TEXT_ONLY to Bob, got %+v", hub.events)
	}

	// The history stub endpoint reports the same mode so older clients cannot guess it.
	stubResp := postJSON(t, mux, tokA, "/api/v1/groups/history/stubs", GroupHistoryStubsRequest{
		GroupID:  groupID,
		JoinedAt: 1,
	})
	if stubResp.Code != http.StatusOK {
		t.Fatalf("expected 200 from history stubs, got %d", stubResp.Code)
	}
	var stubs GroupHistoryStubsResponse
	if err := json.Unmarshal(stubResp.Body.Bytes(), &stubs); err != nil {
		t.Fatalf("decode history stubs: %v", err)
	}
	if stubs.NewMemberHistoryMode != HistoryModeTextOnly {
		t.Fatalf("history stub response must report TEXT_ONLY, got %q", stubs.NewMemberHistoryMode)
	}
}
