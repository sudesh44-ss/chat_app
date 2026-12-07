package groups

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"

	"nexa/wire/internal/identity"
)

func TestGroupInviteRequestGate_HoldsUntilAcceptAndDeclineCleansUp(t *testing.T) {
	idStore, err := identity.NewStore(t.TempDir() + "/ident.json")
	if err != nil {
		t.Fatalf("identity store error: %v", err)
	}
	creatorTok := createUserSession(t, idStore, "NX-CREATOR", "Creator")
	bobTok := createUserSession(t, idStore, "NX-BOB", "Bob")
	carolTok := createUserSession(t, idStore, "NX-CAROL", "Carol")

	repo := NewMemoryRepository(idStore)
	hubSpy := &spyHub{}
	h := NewHandler(repo, idStore, hubSpy)
	mux := http.NewServeMux()
	h.RegisterRoutes(mux)

	createTestGroup(t, mux, creatorTok, "GRP-REQ-GATE", "NX-CREATOR")

	// Creator adds Bob & Carol with RequireAcceptIfUnknown = true -> must gate into pending invites
	wAdd := postJSON(t, mux, creatorTok, "/api/v1/groups/members/add", AddMembersRequest{
		GroupID:                "GRP-REQ-GATE",
		MemberNxIDs:            []string{"NX-BOB", "NX-CAROL"},
		RequireAcceptIfUnknown: true,
	})
	if wAdd.Code != http.StatusOK {
		t.Fatalf("add members gated failed: %d %s", wAdd.Code, wAdd.Body.String())
	}

	ctx := context.Background()
	isBobMember, _ := repo.IsMember(ctx, "GRP-REQ-GATE", "NX-BOB")
	if isBobMember {
		t.Fatalf("Bob must NOT become active member before accepting Group Message Request")
	}

	// Bob fetches pending invites
	req, _ := http.NewRequest(http.MethodGet, "/api/v1/groups/invites/pending", nil)
	req.Header.Set("Authorization", "Bearer "+bobTok)
	wPending := httptest.NewRecorder()
	mux.ServeHTTP(wPending, req)
	if wPending.Code != http.StatusOK {
		t.Fatalf("pending invites failed: %d %s", wPending.Code, wPending.Body.String())
	}
	var pendingResp struct {
		PendingInvites []PendingGroupInvite `json:"pending_invites"`
	}
	if err := json.Unmarshal(wPending.Body.Bytes(), &pendingResp); err != nil {
		t.Fatalf("unmarshal pending invites: %v", err)
	}
	if len(pendingResp.PendingInvites) != 1 || pendingResp.PendingInvites[0].GroupID != "GRP-REQ-GATE" {
		t.Fatalf("unexpected pending invites for Bob: %+v", pendingResp.PendingInvites)
	}

	// Bob accepts -> becomes active member
	wAccept := postJSON(t, mux, bobTok, "/api/v1/groups/invites/respond", GroupInviteRespondRequest{
		GroupID: "GRP-REQ-GATE",
		Action:  "ACCEPT",
	})
	if wAccept.Code != http.StatusOK {
		t.Fatalf("accept invite failed: %d %s", wAccept.Code, wAccept.Body.String())
	}
	isBobMember, _ = repo.IsMember(ctx, "GRP-REQ-GATE", "NX-BOB")
	if !isBobMember {
		t.Fatalf("Bob should be admitted as active member after ACCEPT")
	}

	// Carol declines (DELETE) -> never admitted, invite removed
	wDecline := postJSON(t, mux, carolTok, "/api/v1/groups/invites/respond", GroupInviteRespondRequest{
		GroupID: "GRP-REQ-GATE",
		Action:  "DELETE",
	})
	if wDecline.Code != http.StatusOK {
		t.Fatalf("decline invite failed: %d %s", wDecline.Code, wDecline.Body.String())
	}
	isCarolMember, _ := repo.IsMember(ctx, "GRP-REQ-GATE", "NX-CAROL")
	if isCarolMember {
		t.Fatalf("Carol must NOT be admitted after DELETE")
	}
	if left := h.gov.PendingInvitesForUser("NX-CAROL"); len(left) != 0 {
		t.Fatalf("expected 0 pending invites left for Carol, got %d", len(left))
	}
}
