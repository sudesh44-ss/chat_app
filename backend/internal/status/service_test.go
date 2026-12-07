package status

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"nexa/wire/internal/identity"
	"nexa/wire/internal/media"
)

type mockRelChecker struct {
	connected map[string]bool
	blocked   map[string]bool
}

func (m *mockRelChecker) IsBlocked(_ context.Context, a, b string) (bool, error) {
	return m.blocked[a+"|"+b], nil
}

func (m *mockRelChecker) IsConnected(_ context.Context, a, b string) (bool, error) {
	return m.connected[a+"|"+b] || m.connected[b+"|"+a], nil
}

type mockGroupChecker struct {
	members map[string]map[string]string // groupId -> nxId -> role
}

func (m *mockGroupChecker) IsMember(_ context.Context, gid, nxID string) (bool, error) {
	_, ok := m.members[gid][nxID]
	return ok, nil
}

func (m *mockGroupChecker) GetGroupMembers(_ context.Context, gid string) ([]string, error) {
	var out []string
	for k := range m.members[gid] {
		out = append(out, k)
	}
	return out, nil
}

func (m *mockGroupChecker) GetMemberRole(_ context.Context, gid, nxID string) (string, error) {
	return m.members[gid][nxID], nil
}

type mockBroadcaster struct {
	events []string
}

func (b *mockBroadcaster) BroadcastEventToNxID(nxID, eventType string, _ interface{}) {
	b.events = append(b.events, nxID+":"+eventType)
}

func createSess(t *testing.T, idRepo *identity.Store, nxID string) string {
	t.Helper()
	tok := "tok_" + nxID
	now := time.Now().UnixMilli()
	_ = idRepo.CreateAccount(&identity.UserAccount{
		ID:           "usr_" + nxID,
		NxID:         nxID,
		ProfileName:  nxID,
		PublicKeyHex: "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
		CreatedAt:    now,
		UpdatedAt:    now,
	})
	_ = idRepo.CreateSession(&identity.Session{
		Token:     tok,
		AccountID: "usr_" + nxID,
		NxID:      nxID,
		DeviceID:  "dev_" + nxID,
		ExpiresAt: time.Now().Add(time.Hour).UnixMilli(),
		CreatedAt: now,
	})
	return tok
}

func TestPublishFeedViewRevokeAndAutoPurge_ZeroPermanentCloud(t *testing.T) {
	idStore, err := identity.NewStore(t.TempDir() + "/ident.json")
	if err != nil {
		t.Fatalf("identity store error: %v", err)
	}
	aliceTok := createSess(t, idStore, "NX-ALICE")
	bobTok := createSess(t, idStore, "NX-BOB")
	charlieTok := createSess(t, idStore, "NX-CHARLIE")
	strangerTok := createSess(t, idStore, "NX-STRANGER")

	rel := &mockRelChecker{
		connected: map[string]bool{
			"NX-ALICE|NX-BOB":     true,
			"NX-ALICE|NX-CHARLIE": true,
		},
		blocked: map[string]bool{
			"NX-ALICE|NX-BLOCKED": true,
		},
	}
	grp := &mockGroupChecker{
		members: map[string]map[string]string{
			"GRP-1": {"NX-ALICE": "ADMIN", "NX-BOB": "MEMBER"},
		},
	}
	blobs := media.NewEphemeralBlobStore(64*1024*1024, []byte("secret-key-32-bytes-long-testing!"))
	hubSpy := &mockBroadcaster{}
	stStore := NewStore()
	h := NewHandler(stStore, idStore, rel, grp, blobs, hubSpy)
	mux := http.NewServeMux()
	h.RegisterRoutes(mux)

	// 1. Oversized (> 15 MB) media rejected
	bigBody, _ := json.Marshal(map[string]interface{}{
		"status_id":        "st_too_big",
		"status_type":      "VIDEO",
		"has_media":        true,
		"media_size_bytes": media.MaxStatusMediaBytes + 1,
	})
	reqBig, _ := http.NewRequest(http.MethodPost, "/api/v1/status/publish", bytes.NewReader(bigBody))
	reqBig.Header.Set("Authorization", "Bearer "+aliceTok)
	wBig := httptest.NewRecorder()
	mux.ServeHTTP(wBig, reqBig)
	if wBig.Code != http.StatusRequestEntityTooLarge {
		t.Fatalf("expected 413 for >15MB status media, got %d", wBig.Code)
	}

	// 2. Alice publishes personal status with EXCEPT Charlie
	pubBody, _ := json.Marshal(map[string]interface{}{
		"status_id":        "st_alice_1",
		"status_type":      "IMAGE",
		"has_media":        true,
		"media_size_bytes": 1024,
		"sha256":           "deadbeef",
		"audience_mode":    "EXCEPT",
		"excluded_nx_ids":  []string{"NX-CHARLIE"},
	})
	reqPub, _ := http.NewRequest(http.MethodPost, "/api/v1/status/publish", bytes.NewReader(pubBody))
	reqPub.Header.Set("Authorization", "Bearer "+aliceTok)
	wPub := httptest.NewRecorder()
	mux.ServeHTTP(wPub, reqPub)
	if wPub.Code != http.StatusOK {
		t.Fatalf("publish failed: %d %s", wPub.Code, wPub.Body.String())
	}
	_ = blobs.Put("status_24h/NX-ALICE/st_alice_1.enc", []byte("enc"), "", media.DefaultStatusTTL)

	checkFeedCount := func(tok string) int {
		r, _ := http.NewRequest(http.MethodGet, "/api/v1/status/feed", nil)
		r.Header.Set("Authorization", "Bearer "+tok)
		w := httptest.NewRecorder()
		mux.ServeHTTP(w, r)
		var out struct {
			Statuses []StatusRingEntry `json:"statuses"`
		}
		_ = json.Unmarshal(w.Body.Bytes(), &out)
		return len(out.Statuses)
	}
	if got := checkFeedCount(bobTok); got != 1 {
		t.Fatalf("expected Bob to see 1 status, got %d", got)
	}
	if got := checkFeedCount(charlieTok); got != 0 {
		t.Fatalf("expected excluded Charlie to see 0 statuses, got %d", got)
	}
	if got := checkFeedCount(strangerTok); got != 0 {
		t.Fatalf("expected unconnected stranger to see 0 statuses, got %d", got)
	}

	// 3. View ack
	viewBody, _ := json.Marshal(map[string]string{"status_id": "st_alice_1"})
	reqView, _ := http.NewRequest(http.MethodPost, "/api/v1/status/view", bytes.NewReader(viewBody))
	reqView.Header.Set("Authorization", "Bearer "+bobTok)
	wView := httptest.NewRecorder()
	mux.ServeHTTP(wView, reqView)
	if wView.Code != http.StatusOK {
		t.Fatalf("view failed: %d", wView.Code)
	}

	// 4. Instant Revoke wipes metadata + ephemeral R2/RAM blob
	revBody, _ := json.Marshal(map[string]string{"status_id": "st_alice_1"})
	reqRev, _ := http.NewRequest(http.MethodPost, "/api/v1/status/revoke", bytes.NewReader(revBody))
	reqRev.Header.Set("Authorization", "Bearer "+aliceTok)
	wRev := httptest.NewRecorder()
	mux.ServeHTTP(wRev, reqRev)
	if wRev.Code != http.StatusOK {
		t.Fatalf("revoke failed: %d", wRev.Code)
	}
	if blobs.RetainedBytes() != 0 {
		t.Fatalf("expected ephemeral media blob purged on revoke, retained=%d", blobs.RetainedBytes())
	}

	// 5. Group Admin-only status gate & 24h auto-purge
	h.SetGroupStatusAdminsOnly("GRP-1", true)
	grpBody, _ := json.Marshal(map[string]interface{}{
		"status_id":   "st_grp_mem",
		"group_id":    "GRP-1",
		"status_type": "TEXT",
	})
	reqGrpMem, _ := http.NewRequest(http.MethodPost, "/api/v1/status/publish", bytes.NewReader(grpBody))
	reqGrpMem.Header.Set("Authorization", "Bearer "+bobTok)
	wGrpMem := httptest.NewRecorder()
	mux.ServeHTTP(wGrpMem, reqGrpMem)
	if wGrpMem.Code != http.StatusForbidden {
		t.Fatalf("expected 403 for non-admin when AdminsOnly is true, got %d", wGrpMem.Code)
	}

	now := time.Now()
	_, _ = stStore.Publish(StatusRingEntry{
		StatusID:    "st_exp_1",
		AuthorNxID:  "NX-ALICE",
		CreatedAtMs: now.Add(-25 * time.Hour).UnixMilli(),
		ExpiresAtMs: now.Add(-1 * time.Hour).UnixMilli(),
	}, now)
	if removed := stStore.PruneExpired(now); removed != 1 {
		t.Fatalf("expected 1 expired status pruned after 24h, got %d", removed)
	}
}
