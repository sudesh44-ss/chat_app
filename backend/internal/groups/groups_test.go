package groups

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"nexa/wire/internal/identity"
)

type spyHub struct {
	events []map[string]interface{}
}

func (s *spyHub) BroadcastEventToNxID(nxId string, eventType string, payload interface{}) {
	s.events = append(s.events, map[string]interface{}{
		"nx_id":   nxId,
		"type":    eventType,
		"payload": payload,
	})
}

func createUserSession(t *testing.T, store *identity.Store, nxID, name string) string {
	now := time.Now().UnixMilli()
	hexSuffix := nxID
	if len(hexSuffix) > 12 {
		hexSuffix = hexSuffix[len(hexSuffix)-12:]
	}
	pubHex := "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
	pubHex = pubHex[:64-len(hexSuffix)] + hexSuffix
	acc := &identity.UserAccount{
		ID:           "usr_" + nxID,
		NxID:         nxID,
		ProfileName:  name,
		PublicKeyHex: pubHex,
		CreatedAt:    now,
		UpdatedAt:    now,
	}
	if err := store.CreateAccount(acc); err != nil {
		t.Fatalf("create account %s failed: %v", nxID, err)
	}
	tok := "tok_" + nxID
	if err := store.CreateSession(&identity.Session{
		Token:     tok,
		AccountID: acc.ID,
		NxID:      nxID,
		DeviceID:  "dev_" + nxID,
		ExpiresAt: now + 3600*1000,
		CreatedAt: now,
	}); err != nil {
		t.Fatalf("create session %s failed: %v", nxID, err)
	}
	return tok
}

func postJSON(t *testing.T, mux *http.ServeMux, token, path string, payload interface{}) *httptest.ResponseRecorder {
	t.Helper()
	body, _ := json.Marshal(payload)
	req := httptest.NewRequest(http.MethodPost, path, bytes.NewReader(body))
	req.Header.Set("Authorization", "Bearer "+token)
	w := httptest.NewRecorder()
	mux.ServeHTTP(w, req)
	return w
}

func createTestGroup(t *testing.T, mux *http.ServeMux, adminToken, groupID string, members ...string) {
	t.Helper()
	w := postJSON(t, mux, adminToken, "/api/v1/groups", CreateGroupRequest{
		GroupID:     groupID,
		Title:       "Rotation Group",
		MemberNxIDs: members,
	})
	if w.Code != http.StatusCreated {
		t.Fatalf("create group failed: %d (%s)", w.Code, w.Body.String())
	}
}

func TestGroupMemberRemovalAndLeaveTriggerSenderKeyRotation(t *testing.T) {
	store, err := identity.NewStore(t.TempDir() + "/ident.json")
	if err != nil {
		t.Fatalf("identity store error: %v", err)
	}
	tokAlice := createUserSession(t, store, "NX-ALICE-01", "Alice")
	tokBob := createUserSession(t, store, "NX-BOB-02", "Bob")
	tokCarol := createUserSession(t, store, "NX-CAROL-03", "Carol")

	repo := NewMemoryRepository(store)
	hub := &spyHub{}
	handler := NewHandler(repo, store, hub)
	mux := http.NewServeMux()
	handler.RegisterRoutes(mux)

	createTestGroup(t, mux, tokAlice, "GRP-KICK-100", "NX-BOB-02", "NX-CAROL-03")
	startEvents := len(hub.events)

	// 1. Non-admin cannot kick another member.
	forbidden := postJSON(t, mux, tokCarol, "/api/v1/groups/members/remove", RemoveMembersRequest{
		GroupID:     "GRP-KICK-100",
		MemberNxIDs: []string{"NX-ALICE-01"},
	})
	if forbidden.Code != http.StatusForbidden {
		t.Fatalf("expected 403 for non-admin kick, got %d", forbidden.Code)
	}

	// 2. Admin removes Bob -> Bob is no longer active, remaining members get a rotation trigger.
	kick := postJSON(t, mux, tokAlice, "/api/v1/groups/members/remove", RemoveMembersRequest{
		GroupID:     "GRP-KICK-100",
		MemberNxIDs: []string{"NX-BOB-02"},
	})
	if kick.Code != http.StatusOK {
		t.Fatalf("expected 200 on admin kick, got %d (%s)", kick.Code, kick.Body.String())
	}
	isBobMember, _ := repo.IsMember(context.Background(), "GRP-KICK-100", "NX-BOB-02")
	if isBobMember {
		t.Fatalf("removed member is still active")
	}

	var bobGotRemoval, carolGotRotation bool
	for _, ev := range hub.events[startEvents:] {
		eventType, _ := ev["type"].(string)
		if ev["nx_id"] == "NX-BOB-02" && eventType == "GROUP_MEMBER_REMOVED" {
			bobGotRemoval = true
			payload, _ := ev["payload"].(map[string]interface{})
			if payload != nil {
				if rotate, ok := payload["rotate_sender_keys"].(bool); !ok || !rotate {
					t.Fatalf("removal event missing rotate_sender_keys trigger: %+v", payload)
				}
			}
		}
		if ev["nx_id"] == "NX-CAROL-03" && eventType == "GROUP_MEMBER_REMOVED" {
			carolGotRotation = true
		}
	}
	if !bobGotRemoval || !carolGotRotation {
		t.Fatalf("expected removal push to Bob and rotation push to Carol, events=%+v", hub.events[startEvents:])
	}

	// 3. A removed member cannot use the leave endpoint.
	bobLeave := postJSON(t, mux, tokBob, "/api/v1/groups/members/leave", LeaveGroupRequest{GroupID: "GRP-KICK-100"})
	if bobLeave.Code != http.StatusForbidden {
		t.Fatalf("expected 403 when removed member leaves, got %d", bobLeave.Code)
	}

	// 4. Carol leaves voluntarily -> remaining Alice is told to rotate sender keys.
	leaveStart := len(hub.events)
	leave := postJSON(t, mux, tokCarol, "/api/v1/groups/members/leave", LeaveGroupRequest{GroupID: "GRP-KICK-100"})
	if leave.Code != http.StatusOK {
		t.Fatalf("expected 200 on leave, got %d (%s)", leave.Code, leave.Body.String())
	}
	isCarolMember, _ := repo.IsMember(context.Background(), "GRP-KICK-100", "NX-CAROL-03")
	if isCarolMember {
		t.Fatalf("left member is still active")
	}
	foundLeftEvent := false
	for _, ev := range hub.events[leaveStart:] {
		if ev["nx_id"] == "NX-ALICE-01" && ev["type"] == "GROUP_MEMBER_LEFT" {
			foundLeftEvent = true
		}
	}
	if !foundLeftEvent {
		t.Fatalf("expected GROUP_MEMBER_LEFT rotation trigger to Alice, events=%+v", hub.events[leaveStart:])
	}
}

func TestGroupMediaReferenceCountingThroughHTTP(t *testing.T) {
	store, err := identity.NewStore(t.TempDir() + "/ident.json")
	if err != nil {
		t.Fatalf("identity store error: %v", err)
	}
	tokAlice := createUserSession(t, store, "NX-ALICE-01", "Alice")
	tokBob := createUserSession(t, store, "NX-BOB-02", "Bob")
	tokCarol := createUserSession(t, store, "NX-CAROL-03", "Carol")
	tokDave := createUserSession(t, store, "NX-DAVE-04", "Dave")

	repo := NewMemoryRepository(store)
	handler := NewHandler(repo, store, &spyHub{})
	mux := http.NewServeMux()
	handler.RegisterRoutes(mux)

	createTestGroup(t, mux, tokAlice, "GRP-MEDIA-200", "NX-BOB-02", "NX-CAROL-03")

	sha := "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"
	register := postJSON(t, mux, tokAlice, "/api/v1/groups/media/register", GroupMediaRegisterRequest{
		GroupID:  "GRP-MEDIA-200",
		ObjectID: "r2_grp_obj_200",
		SHA256:   sha,
	})
	if register.Code != http.StatusOK {
		t.Fatalf("expected 200 media register, got %d (%s)", register.Code, register.Body.String())
	}
	var ref GroupMediaRefResponse
	if err := json.Unmarshal(register.Body.Bytes(), &ref); err != nil {
		t.Fatalf("decode media ref: %v", err)
	}
	if ref.RemainingDownloads != 2 || ref.TotalRecipients != 2 {
		t.Fatalf("expected 2 recipient slots, got remaining=%d total=%d", ref.RemainingDownloads, ref.TotalRecipients)
	}

	// Sender cannot consume a recipient slot.
	senderDownload := postJSON(t, mux, tokAlice, "/api/v1/groups/media/downloaded", GroupMediaDownloadRequest{
		GroupID: "GRP-MEDIA-200", ObjectID: "r2_grp_obj_200",
	})
	if senderDownload.Code != http.StatusForbidden {
		t.Fatalf("expected 403 for sender download slot, got %d", senderDownload.Code)
	}

	bobFirst := postJSON(t, mux, tokBob, "/api/v1/groups/media/downloaded", GroupMediaDownloadRequest{
		GroupID: "GRP-MEDIA-200", ObjectID: "r2_grp_obj_200",
	})
	var bobResp GroupMediaDownloadResponse
	json.Unmarshal(bobFirst.Body.Bytes(), &bobResp)
	if bobResp.DeleteNow || bobResp.RemainingDownloads != 1 {
		t.Fatalf("first download wrong: %+v", bobResp)
	}
	// Idempotent double tap.
	bobSecond := postJSON(t, mux, tokBob, "/api/v1/groups/media/downloaded", GroupMediaDownloadRequest{
		GroupID: "GRP-MEDIA-200", ObjectID: "r2_grp_obj_200",
	})
	json.Unmarshal(bobSecond.Body.Bytes(), &bobResp)
	if bobResp.DeleteNow || bobResp.RemainingDownloads != 1 {
		t.Fatalf("duplicate download decremented twice: %+v", bobResp)
	}

	carol := postJSON(t, mux, tokCarol, "/api/v1/groups/media/downloaded", GroupMediaDownloadRequest{
		GroupID: "GRP-MEDIA-200", ObjectID: "r2_grp_obj_200",
	})
	var carolResp GroupMediaDownloadResponse
	json.Unmarshal(carol.Body.Bytes(), &carolResp)
	if !carolResp.DeleteNow || carolResp.RemainingDownloads != 0 {
		t.Fatalf("final download must delete the R2 object: %+v", carolResp)
	}

	// Non-members cannot register or consume group media.
	daveRegister := postJSON(t, mux, tokDave, "/api/v1/groups/media/register", GroupMediaRegisterRequest{
		GroupID: "GRP-MEDIA-200", ObjectID: "r2_grp_obj_201", SHA256: sha,
	})
	if daveRegister.Code != http.StatusForbidden {
		t.Fatalf("expected 403 for non-member media register, got %d", daveRegister.Code)
	}
	daveDownload := postJSON(t, mux, tokDave, "/api/v1/groups/media/downloaded", GroupMediaDownloadRequest{
		GroupID: "GRP-MEDIA-200", ObjectID: "r2_grp_obj_200",
	})
	if daveDownload.Code != http.StatusForbidden {
		t.Fatalf("expected 403 for non-member media download, got %d", daveDownload.Code)
	}
}

func TestGroupLifecycle_CreateSyncPermissionsAndHubAuth(t *testing.T) {
	store, err := identity.NewStore(t.TempDir() + "/ident.json")
	if err != nil {
		t.Fatalf("identity store error: %v", err)
	}
	tokA := createUserSession(t, store, "NX-ALICE-01", "Alice")
	tokB := createUserSession(t, store, "NX-BOB-02", "Bob")

	repo := NewMemoryRepository(store)
	hub := &spyHub{}
	handler := NewHandler(repo, store, hub)
	mux := http.NewServeMux()
	handler.RegisterRoutes(mux)

	// 1. Alice creates group with Bob
	bodyBytes, _ := json.Marshal(CreateGroupRequest{
		GroupID:     "GRP-TEST-100",
		Title:       "Project Titan",
		Description: "End-to-end group sync",
		MemberNxIDs: []string{"NX-BOB-02"},
	})
	req := httptest.NewRequest(http.MethodPost, "/api/v1/groups", bytes.NewReader(bodyBytes))
	req.Header.Set("Authorization", "Bearer "+tokA)
	w := httptest.NewRecorder()
	mux.ServeHTTP(w, req)
	if w.Code != http.StatusCreated {
		t.Fatalf("expected 201 Created, got %d (%s)", w.Code, w.Body.String())
	}

	// Verify Bob received GROUP_CREATED and ADDED_TO_GROUP pushes
	if len(hub.events) != 2 || hub.events[0]["nx_id"] != "NX-BOB-02" {
		t.Fatalf("expected 2 real-time push events to Bob, got %+v", hub.events)
	}

	// 2. Bob fetches GET /api/v1/groups/my and sees AddedBy Alice
	myReq := httptest.NewRequest(http.MethodGet, "/api/v1/groups/my", nil)
	myReq.Header.Set("Authorization", "Bearer "+tokB)
	myW := httptest.NewRecorder()
	mux.ServeHTTP(myW, myReq)
	if myW.Code != http.StatusOK {
		t.Fatalf("expected 200 OK on /api/v1/groups/my, got %d", myW.Code)
	}
	var myResp struct {
		Groups []*GroupRecord `json:"groups"`
		Total  int            `json:"total"`
	}
	if err := json.Unmarshal(myW.Body.Bytes(), &myResp); err != nil {
		t.Fatalf("decode my groups error: %v", err)
	}
	if myResp.Total != 1 || myResp.Groups[0].AddedByName != "Alice" {
		t.Fatalf("expected Bob to see 1 group added by Alice, got %+v", myResp)
	}

	// 3. Bob (MEMBER) cannot lock permissions; Alice (ADMIN) can
	permBytes, _ := json.Marshal(UpdatePermissionsRequest{
		GroupID:         "GRP-TEST-100",
		SendPermission:  PermAdminsOnly,
		ReplyPermission: PermAdminsOnly,
	})
	bobPermReq := httptest.NewRequest(http.MethodPost, "/api/v1/groups/permissions", bytes.NewReader(permBytes))
	bobPermReq.Header.Set("Authorization", "Bearer "+tokB)
	bobPermW := httptest.NewRecorder()
	mux.ServeHTTP(bobPermW, bobPermReq)
	if bobPermW.Code != http.StatusForbidden {
		t.Fatalf("expected 403 Forbidden for non-admin Bob, got %d", bobPermW.Code)
	}

	alicePermReq := httptest.NewRequest(http.MethodPost, "/api/v1/groups/permissions", bytes.NewReader(permBytes))
	alicePermReq.Header.Set("Authorization", "Bearer "+tokA)
	alicePermW := httptest.NewRecorder()
	mux.ServeHTTP(alicePermW, alicePermReq)
	if alicePermW.Code != http.StatusOK {
		t.Fatalf("expected 200 OK for admin Alice, got %d", alicePermW.Code)
	}

	// 4. Verify GroupMembershipProvider interface values for Hub routing
	sendPerm, replyPerm, _ := repo.GetGroupPermissions(context.Background(), "GRP-TEST-100")
	if sendPerm != PermAdminsOnly || replyPerm != PermAdminsOnly {
		t.Fatalf("expected ADMINS_ONLY perms persisted, got send=%s reply=%s", sendPerm, replyPerm)
	}
}
