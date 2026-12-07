package follows

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"nexa/wire/internal/identity"
)

type mockHub struct {
	events []string
}

func (m *mockHub) BroadcastEventToNxID(nxId string, eventType string, payload interface{}) {
	m.events = append(m.events, nxId+":"+eventType)
}

type mockRel struct {
	blocked   map[string]bool
	connected map[string]bool
}

func (m *mockRel) IsBlocked(ctx context.Context, userA, userB string) (bool, error) {
	return m.blocked[userA+":"+userB] || m.blocked[userB+":"+userA], nil
}

func (m *mockRel) IsConnected(ctx context.Context, userA, userB string) (bool, error) {
	return m.connected[userA+":"+userB] || m.connected[userB+":"+userA], nil
}

func setupFollowEnv(t *testing.T) (*identity.Store, *MemoryRepository, *Handler, *mockHub, *mockRel) {
	identStore, err := identity.NewStore(t.TempDir() + "/identities.json")
	if err != nil {
		t.Fatalf("failed to create identity store: %v", err)
	}
	rel := &mockRel{blocked: map[string]bool{}, connected: map[string]bool{}}
	repo := NewMemoryRepository(identStore, rel)
	hub := &mockHub{}
	handler := NewHandler(repo, identStore, hub)
	return identStore, repo, handler, hub, rel
}

type mockConnRemover struct {
	removed []string
}

func (m *mockConnRemover) RemoveConnection(ctx context.Context, userNxID, targetNxID string) error {
	m.removed = append(m.removed, userNxID+":"+targetNxID)
	return nil
}

func createUser(t *testing.T, store *identity.Store, nxID, name string) string {
	now := time.Now().UnixMilli()
	// Each account needs its own public key: identity.Store enforces one account per key.
	keySum := sha256.Sum256([]byte("pub:" + nxID))
	acc := &identity.UserAccount{
		ID:           "usr_" + nxID,
		NxID:         nxID,
		ProfileName:  name,
		PublicKeyHex: hex.EncodeToString(keySum[:]),
		CreatedAt:    now,
		UpdatedAt:    now,
	}
	if err := store.CreateAccount(acc); err != nil {
		t.Fatalf("create account: %v", err)
	}
	dev := &identity.Device{
		DeviceID:     "dev_" + nxID,
		AccountID:    acc.ID,
		NxID:         nxID,
		PublicKeyHex: acc.PublicKeyHex,
		CreatedAt:    now,
		LastActiveAt: now,
	}
	if err := store.RegisterDevice(dev); err != nil {
		t.Fatalf("register device: %v", err)
	}
	tok := "tok_" + nxID
	if err := store.CreateSession(&identity.Session{
		Token:     tok,
		AccountID: acc.ID,
		NxID:      nxID,
		DeviceID:  dev.DeviceID,
		ExpiresAt: now + 3600*1000,
		CreatedAt: now,
	}); err != nil {
		t.Fatalf("create session: %v", err)
	}
	return tok
}

func TestFollowUnfollowAndMutualFlow(t *testing.T) {
	store, repo, handler, hub, _ := setupFollowEnv(t)
	connRemover := &mockConnRemover{}
	handler.SetConnectionRemover(connRemover)
	tokA := createUser(t, store, "NX-ALICE001", "Alice")
	tokB := createUser(t, store, "NX-BOB00001", "Bob")

	mux := http.NewServeMux()
	handler.RegisterRoutes(mux)

	// 1. Alice follows Bob
	req := httptest.NewRequest(http.MethodPost, "/api/v1/users/NX-BOB00001/follow", nil)
	req.Header.Set("Authorization", "Bearer "+tokA)
	w := httptest.NewRecorder()
	mux.ServeHTTP(w, req)
	if w.Code != http.StatusOK {
		t.Fatalf("expected 200, got %d: %s", w.Code, w.Body.String())
	}

	statsB, err := repo.GetFollowStats(context.Background(), "NX-ALICE001", "NX-BOB00001")
	if err != nil {
		t.Fatalf("get stats: %v", err)
	}
	if !statsB.IsFollowing || statsB.IsMutual || statsB.FollowersCount != 1 {
		t.Fatalf("unexpected stats after 1-way follow: %+v", statsB)
	}

	// 2. Bob follows Alice -> mutual becomes true
	req2 := httptest.NewRequest(http.MethodPost, "/api/v1/users/NX-ALICE001/follow", nil)
	req2.Header.Set("Authorization", "Bearer "+tokB)
	w2 := httptest.NewRecorder()
	mux.ServeHTTP(w2, req2)
	if w2.Code != http.StatusOK {
		t.Fatalf("expected 200, got %d", w2.Code)
	}

	statsA, err := repo.GetFollowStats(context.Background(), "NX-BOB00001", "NX-ALICE001")
	if err != nil {
		t.Fatalf("get stats: %v", err)
	}
	if !statsA.IsMutual || !statsA.IsFollowing || !statsA.IsFollowedBy {
		t.Fatalf("expected mutual follow: %+v", statsA)
	}
	if len(hub.events) < 2 {
		t.Fatalf("expected websocket events dispatched, got %v", hub.events)
	}

	// 3. Alice unfollows Bob -> mutual resets
	reqDel := httptest.NewRequest(http.MethodDelete, "/api/v1/users/NX-BOB00001/follow", nil)
	reqDel.Header.Set("Authorization", "Bearer "+tokA)
	wDel := httptest.NewRecorder()
	mux.ServeHTTP(wDel, reqDel)
	if wDel.Code != http.StatusOK {
		t.Fatalf("expected 200 on delete, got %d", wDel.Code)
	}
	mutual, _ := repo.IsMutualFollow(context.Background(), "NX-ALICE001", "NX-BOB00001")
	if mutual {
		t.Fatalf("expected mutual=false after unfollow")
	}
	if len(connRemover.removed) != 1 || connRemover.removed[0] != "NX-ALICE001:NX-BOB00001" {
		t.Fatalf("expected connection removal on unfollow, got %v", connRemover.removed)
	}
}

func TestFollowPolicyRequireApprovalAndContactsOnly(t *testing.T) {
	store, repo, handler, _, rel := setupFollowEnv(t)
	tokA := createUser(t, store, "NX-ALICE002", "Alice")
	tokB := createUser(t, store, "NX-BOB00002", "Bob")

	mux := http.NewServeMux()
	handler.RegisterRoutes(mux)

	// Bob enables REQUIRE_APPROVAL
	policyBody, _ := json.Marshal(map[string]string{"follow_policy": "REQUIRE_APPROVAL"})
	reqPol := httptest.NewRequest(http.MethodPost, "/api/v1/users/privacy/follow-policy", bytes.NewReader(policyBody))
	reqPol.Header.Set("Authorization", "Bearer "+tokB)
	wPol := httptest.NewRecorder()
	mux.ServeHTTP(wPol, reqPol)
	if wPol.Code != http.StatusOK {
		t.Fatalf("expected 200 setting policy, got %d", wPol.Code)
	}

	// Alice follows Bob -> PENDING_APPROVAL
	reqF := httptest.NewRequest(http.MethodPost, "/api/v1/users/NX-BOB00002/follow", nil)
	reqF.Header.Set("Authorization", "Bearer "+tokA)
	wF := httptest.NewRecorder()
	mux.ServeHTTP(wF, reqF)
	if wF.Code != http.StatusOK {
		t.Fatalf("expected 200 on pending follow, got %d", wF.Code)
	}
	stats, _ := repo.GetFollowStats(context.Background(), "NX-ALICE002", "NX-BOB00002")
	if stats.FollowStatus != FollowStatusPendingApproval || stats.IsFollowing || stats.FollowersCount != 0 {
		t.Fatalf("expected pending approval with 0 active count, got %+v", stats)
	}

	// Bob accepts Alice's follow request
	accBody, _ := json.Marshal(map[string]string{"follower_nx_id": "NX-ALICE002"})
	reqAcc := httptest.NewRequest(http.MethodPost, "/api/v1/follows/requests/accept", bytes.NewReader(accBody))
	reqAcc.Header.Set("Authorization", "Bearer "+tokB)
	wAcc := httptest.NewRecorder()
	mux.ServeHTTP(wAcc, reqAcc)
	if wAcc.Code != http.StatusOK {
		t.Fatalf("expected 200 on accept, got %d: %s", wAcc.Code, wAcc.Body.String())
	}
	statsAfter, _ := repo.GetFollowStats(context.Background(), "NX-ALICE002", "NX-BOB00002")
	if statsAfter.FollowStatus != FollowStatusActive || !statsAfter.IsFollowing || statsAfter.FollowersCount != 1 {
		t.Fatalf("expected active follow after approval, got %+v", statsAfter)
	}

	// Test CONTACTS_ONLY rejection then allow when connected
	tokC := createUser(t, store, "NX-CAROL003", "Carol")
	_ = repo.SetFollowPolicy(context.Background(), "NX-BOB00002", FollowPolicyContactsOnly)
	reqC := httptest.NewRequest(http.MethodPost, "/api/v1/users/NX-BOB00002/follow", nil)
	reqC.Header.Set("Authorization", "Bearer "+tokC)
	wC := httptest.NewRecorder()
	mux.ServeHTTP(wC, reqC)
	if wC.Code != http.StatusForbidden {
		t.Fatalf("expected 403 for CONTACTS_ONLY non-contact, got %d", wC.Code)
	}
	rel.connected["NX-CAROL003:NX-BOB00002"] = true
	reqC2 := httptest.NewRequest(http.MethodPost, "/api/v1/users/NX-BOB00002/follow", nil)
	reqC2.Header.Set("Authorization", "Bearer "+tokC)
	wC2 := httptest.NewRecorder()
	mux.ServeHTTP(wC2, reqC2)
	if wC2.Code != http.StatusOK {
		t.Fatalf("expected 200 once connected, got %d", wC2.Code)
	}
}
