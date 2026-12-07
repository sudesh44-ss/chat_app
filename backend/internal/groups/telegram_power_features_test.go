package groups

import (
	"context"
	"net/http"
	"testing"
	"time"

	"nexa/wire/internal/identity"
)

func TestGovernanceStoreTopicsAnonymousAdminCustomTitleAndRestrictions(t *testing.T) {
	store := NewGovernanceStore()
	groupID := "GRP-POWER-1"

	// 1. Topics / Forum Mode
	topicsEnabled := true
	hideService := true
	rules := "1. Be respectful\n2. Post notes in #Resources"
	store.SetPowerSettings(groupID, &topicsEnabled, &hideService, &rules)

	te, hs, rt := store.PowerSettings(groupID)
	if !te || !hs || rt != rules {
		t.Fatalf("unexpected power settings: te=%v hs=%v rt=%q", te, hs, rt)
	}
	topics := store.AddTopic(groupID, ForumTopic{
		TopicID:   "topic_notes",
		Title:     "Notes-PDFs",
		IconEmoji: "📚",
		CreatedAt: time.Now().UnixMilli(),
	})
	if len(topics) < 3 {
		t.Fatalf("expected default General/Announcements + Notes-PDFs topic, got %d", len(topics))
	}

	// 2. Anonymous Admin + Custom Admin Title
	store.SetCustomTitle(groupID, "NX-ADMIN-1", "Tech Lead")
	store.SetRemainAnonymous(groupID, "NX-ADMIN-1", true)
	if got := store.CustomTitle(groupID, "NX-ADMIN-1"); got != "Tech Lead" {
		t.Fatalf("CustomTitle = %q, want Tech Lead", got)
	}
	if !store.RemainAnonymous(groupID, "NX-ADMIN-1") {
		t.Fatalf("expected NX-ADMIN-1 RemainAnonymous = true")
	}

	// 3. Granular Member Restrictions (timed + expiry + ForgetMember scrub)
	nowMs := int64(1_700_000_000_000)
	store.RestrictMember(groupID, MemberRestriction{
		UserNxID:        "NX-USER-2",
		CanSendText:     false,
		CanSendMedia:    false,
		CanSendLinks:    false,
		CanCreatePolls:  false,
		RestrictedUntil: nowMs + 3600_000,
	})
	if r, ok := store.GetMemberRestriction(groupID, "NX-USER-2", nowMs+1000); !ok || r.CanSendText {
		t.Fatalf("expected NX-USER-2 to be text-restricted before expiry, ok=%v r=%+v", ok, r)
	}
	if _, ok := store.GetMemberRestriction(groupID, "NX-USER-2", nowMs+3600_001); ok {
		t.Fatalf("expected NX-USER-2 restriction to expire cleanly after duration")
	}

	// Kicked member governance state is scrubbed cleanly
	store.RestrictMember(groupID, MemberRestriction{UserNxID: "NX-USER-3", CanSendText: false, RestrictedUntil: 0})
	store.ForgetMember(groupID, "NX-USER-3")
	if _, ok := store.GetMemberRestriction(groupID, "NX-USER-3", nowMs); ok {
		t.Fatalf("expected ForgetMember to scrub NX-USER-3 restriction")
	}
}

func TestHandlerCanMemberSendTextEnforcesRestrictionsAndExemptsAdmins(t *testing.T) {
	idStore, err := identity.NewStore(t.TempDir() + "/ident.json")
	if err != nil {
		t.Fatalf("identity store error: %v", err)
	}
	creatorTok := createUserSession(t, idStore, "NX-CREATOR", "Creator")
	_ = createUserSession(t, idStore, "NX-ALICE", "Alice")
	_ = createUserSession(t, idStore, "NX-BOB", "Bob")

	repo := NewMemoryRepository(idStore)
	hubSpy := &spyHub{}
	h := NewHandler(repo, idStore, hubSpy)
	mux := http.NewServeMux()
	h.RegisterRoutes(mux)

	ctx := context.Background()
	createTestGroup(t, mux, creatorTok, "GRP-ENFORCE", "NX-ALICE", "NX-BOB")

	nowMs := time.Now().UnixMilli()
	wRestrict := postJSON(t, mux, creatorTok, "/api/v1/groups/members/restrict", RestrictMemberRequest{
		GroupID:         "GRP-ENFORCE",
		TargetNxID:      "NX-BOB",
		CanSendText:     false,
		CanSendMedia:    false,
		CanSendLinks:    false,
		CanCreatePolls:  false,
		DurationSeconds: 3600,
	})
	if wRestrict.Code != http.StatusOK {
		t.Fatalf("expected 200 on restrict member, got %d: %s", wRestrict.Code, wRestrict.Body.String())
	}

	if h.CanMemberSendText(ctx, "GRP-ENFORCE", "NX-BOB", nowMs+1000) {
		t.Fatalf("expected restricted non-admin NX-BOB to be blocked from posting text")
	}
	if !h.CanMemberSendText(ctx, "GRP-ENFORCE", "NX-CREATOR", nowMs+1000) {
		t.Fatalf("creator/admin must never be blocked by member restriction")
	}
	if !h.CanMemberSendText(ctx, "GRP-ENFORCE", "NX-ALICE", nowMs+1000) {
		t.Fatalf("unrestricted member NX-ALICE should be allowed")
	}

	// Custom admin title & anonymous admin via HTTP endpoint
	title := "Tech Lead"
	anon := true
	wBadge := postJSON(t, mux, creatorTok, "/api/v1/groups/admin/badge", UpdateAdminBadgeRequest{
		GroupID:         "GRP-ENFORCE",
		TargetNxID:      "NX-CREATOR",
		CustomTitle:     &title,
		RemainAnonymous: &anon,
	})
	if wBadge.Code != http.StatusOK {
		t.Fatalf("expected 200 on admin badge update, got %d: %s", wBadge.Code, wBadge.Body.String())
	}
}
