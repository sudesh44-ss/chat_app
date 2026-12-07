package groups

import (
	"encoding/json"
	"net/http"
	"strings"
	"testing"
	"time"

	"nexa/wire/internal/identity"
)

func TestPreJoinMediaStubsAreSanitizedAndSizeLimited(t *testing.T) {
	mb := NewGroupMailbox()
	base := time.Unix(1_700_000_000, 0)

	if _, err := mb.RecordMediaHistoryStub("GRP-HIST", "NX-ALICE", "Alice", MediaCategoryImage, base); err != nil {
		t.Fatalf("record image stub: %v", err)
	}
	if _, err := mb.RecordMediaHistoryStub("GRP-HIST", "NX-BOB", "Bob", MediaCategoryVideo, base.Add(time.Minute)); err != nil {
		t.Fatalf("record video stub: %v", err)
	}
	// Sent after the join: must never be returned as an expired stub.
	if _, err := mb.RecordMediaHistoryStub("GRP-HIST", "NX-ALICE", "Alice", MediaCategoryDocument, base.Add(2*time.Hour)); err != nil {
		t.Fatalf("record post-join stub: %v", err)
	}

	joinedAt := base.Add(time.Hour)
	stubs := mb.PreJoinMediaStubs("GRP-HIST", joinedAt)
	if len(stubs) != 2 {
		t.Fatalf("expected 2 pre-join stubs, got %d", len(stubs))
	}

	for _, stub := range stubs {
		if stub.JSONSize() > MaxHistoryStubBytes {
			t.Fatalf("stub %s exceeds 4 KB: %d", stub.StubID, stub.JSONSize())
		}
		if stub.StubID == "" || !strings.HasPrefix(stub.StubID, "stub_") {
			t.Fatalf("unexpected stub id %q", stub.StubID)
		}
		if stub.SentAt >= joinedAt.UnixMilli() {
			t.Fatalf("post-join stub leaked: sent=%d join=%d", stub.SentAt, joinedAt.UnixMilli())
		}

		raw, err := json.Marshal(stub)
		if err != nil {
			t.Fatalf("marshal stub: %v", err)
		}
		lower := strings.ToLower(string(raw))
		for _, forbidden := range []string{"object_id", "objectid", "sha256", "cek", "http://", "https://", "r2_grp_"} {
			if strings.Contains(lower, forbidden) {
				t.Fatalf("stub leaked forbidden field %q: %s", forbidden, lower)
			}
		}
	}

	if stats := mb.Stats(); stats.HistoryStubs != 3 {
		t.Fatalf("expected 3 recorded history stubs, got %d", stats.HistoryStubs)
	}
}

func TestHistoryStubsArePerGroupIdempotentAndValidated(t *testing.T) {
	mb := NewGroupMailbox()
	base := time.Unix(1_700_000_000, 0)

	first, err := mb.RecordMediaHistoryStub("GRP-A", "NX-ALICE", "Alice", MediaCategoryVideo, base)
	if err != nil {
		t.Fatalf("record first stub: %v", err)
	}
	// Idempotent re-record for the same group/sender/time/category.
	second, err := mb.RecordMediaHistoryStub("GRP-A", "NX-ALICE", "Alice", MediaCategoryVideo, base)
	if err != nil {
		t.Fatalf("record duplicate stub: %v", err)
	}
	if first.StubID != second.StubID {
		t.Fatalf("duplicate stub id changed: %s vs %s", first.StubID, second.StubID)
	}
	if got := len(mb.PreJoinMediaStubs("GRP-A", base.Add(time.Hour))); got != 1 {
		t.Fatalf("expected 1 deduped stub, got %d", got)
	}

	// A different group must never see GRP-A's stubs.
	if got := len(mb.PreJoinMediaStubs("GRP-B", base.Add(time.Hour))); got != 0 {
		t.Fatalf("group isolation failed, got %d stubs", got)
	}

	if _, err := mb.RecordMediaHistoryStub("GRP-A", "NX-ALICE", "Alice", "NOT_A_CATEGORY", base); err != ErrInvalidHistoryStub {
		t.Fatalf("expected ErrInvalidHistoryStub for bad category, got %v", err)
	}
	if _, err := mb.RecordMediaHistoryStub("GRP-A", "NX-ALICE", "Alice", MediaCategoryImage, time.Time{}); err != ErrInvalidHistoryStub {
		t.Fatalf("expected ErrInvalidHistoryStub for zero sentAt, got %v", err)
	}
	if got := mb.PreJoinMediaStubs("GRP-A", time.Time{}); len(got) != 0 {
		t.Fatalf("zero joinedAt must not return stubs, got %d", len(got))
	}
}

func TestHistoryStubsHTTPOnlyReturnsSanitizedPreJoinMedia(t *testing.T) {
	store, err := identity.NewStore(t.TempDir() + "/ident.json")
	if err != nil {
		t.Fatalf("identity store error: %v", err)
	}
	tokAlice := createUserSession(t, store, "NX-ALICE-HS", "Alice")
	tokBob := createUserSession(t, store, "NX-BOB-HS", "Bob")
	tokCarol := createUserSession(t, store, "NX-CAROL-HS", "Carol")

	repo := NewMemoryRepository(store)
	handler := NewHandler(repo, store, &spyHub{})
	mux := http.NewServeMux()
	handler.RegisterRoutes(mux)

	createTestGroup(t, mux, tokAlice, "GRP-HIST-100", "NX-BOB-HS")
	now := time.Now().UnixMilli()

	// Alice shares a video before Bob's join cursor. Registering it also records the sanitized stub.
	reg := postJSON(t, mux, tokAlice, "/api/v1/groups/media/register", GroupMediaRegisterRequest{
		GroupID:           "GRP-HIST-100",
		ObjectID:          "r2_grp_secret_object_123",
		SHA256:            strings.Repeat("a", 64),
		MediaCategory:     MediaCategoryVideo,
		SenderDisplayName: "Alice",
		SentAt:            now - 60_000,
	})
	if reg.Code != http.StatusOK {
		t.Fatalf("register media failed: %d (%s)", reg.Code, reg.Body.String())
	}

	// Bob asks for everything strictly before his join time.
	resp := postJSON(t, mux, tokBob, "/api/v1/groups/history/stubs", GroupHistoryStubsRequest{
		GroupID:  "GRP-HIST-100",
		JoinedAt: now,
	})
	if resp.Code != http.StatusOK {
		t.Fatalf("history stubs failed: %d (%s)", resp.Code, resp.Body.String())
	}
	var body GroupHistoryStubsResponse
	if err := json.NewDecoder(resp.Body).Decode(&body); err != nil {
		t.Fatalf("decode history response: %v", err)
	}
	if body.Count != 1 || len(body.Stubs) != 1 {
		t.Fatalf("expected 1 sanitized stub, got %d", body.Count)
	}
	stub := body.Stubs[0]
	if stub.MediaCategory != MediaCategoryVideo || stub.SenderDisplayName != "Alice" {
		t.Fatalf("unexpected stub: %+v", stub)
	}
	if stub.SentAt != now-60_000 {
		t.Fatalf("unexpected sent_at: %d", stub.SentAt)
	}
	if stub.JSONSize() > MaxHistoryStubBytes {
		t.Fatalf("HTTP stub exceeds 4 KB: %d", stub.JSONSize())
	}

	raw, _ := json.Marshal(body)
	lower := strings.ToLower(string(raw))
	for _, forbidden := range []string{"object_id", "sha256", "cek", "r2_grp_", "download_url"} {
		if strings.Contains(lower, forbidden) {
			t.Fatalf("history HTTP response leaked %q: %s", forbidden, lower)
		}
	}

	// Non-member cannot query the group history.
	nonMember := postJSON(t, mux, tokCarol, "/api/v1/groups/history/stubs", GroupHistoryStubsRequest{
		GroupID:  "GRP-HIST-100",
		JoinedAt: now,
	})
	if nonMember.Code != http.StatusForbidden {
		t.Fatalf("expected 403 for non-member, got %d", nonMember.Code)
	}

	// Missing joined_at is rejected.
	bad := postJSON(t, mux, tokBob, "/api/v1/groups/history/stubs", GroupHistoryStubsRequest{
		GroupID: "GRP-HIST-100",
	})
	if bad.Code != http.StatusBadRequest {
		t.Fatalf("expected 400 for missing joined_at, got %d", bad.Code)
	}
}
