package connection

import (
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"testing"
	"time"

	"nexa/wire/internal/wire"
)

func TestPresenceTTLAndLastSeenMsTracking(t *testing.T) {
	if DefaultPresenceTTL != 45*time.Second {
		t.Fatalf("expected DefaultPresenceTTL to be 45s, got %v", DefaultPresenceTTL)
	}

	pm := NewPresenceManager(nil)
	ctx := context.Background()
	aliceNx := "NX-ALICE-TTL"

	if err := pm.SetPresenceWithOfflineMode(ctx, aliceNx, wire.PresenceStatus_PRESENCE_ONLINE, 0, DefaultPresenceTTL); err != nil {
		t.Fatalf("SetPresenceWithOfflineMode failed: %v", err)
	}
	if pm.GetLastSeenMs(ctx, aliceNx) <= 0 {
		t.Fatalf("expected non-zero last_seen_ms after presence update")
	}

	// Simulate immediate disconnect -> OFFLINE + updated last_seen_ms
	time.Sleep(5 * time.Millisecond)
	_ = pm.SetPresenceWithOfflineMode(ctx, aliceNx, wire.PresenceStatus_PRESENCE_OFFLINE, 0, OfflinePresenceTTL)
	status, _ := pm.GetPresence(ctx, aliceNx)
	if status != wire.PresenceStatus_PRESENCE_OFFLINE {
		t.Fatalf("expected OFFLINE after disconnect, got %v", status)
	}
	if pm.GetLastSeenMs(ctx, aliceNx) <= 0 {
		t.Fatalf("expected last_seen_ms to remain recorded on offline transition")
	}
}

func TestPendingAndBlockedPeersNeverSeeOnlineOrLastSeen(t *testing.T) {
	aliceNx := "NX-ALICE-GATE"
	bobPendingNx := "NX-BOB-PENDING"
	charlieBlockedNx := "NX-CHARLIE-BLK"

	pub, _, _ := ed25519.GenerateKey(rand.Reader)
	hub, _, cleanup := createTestHubWithAccount(t, aliceNx, hex.EncodeToString(pub), "dev_alice")
	defer cleanup()

	pm := NewPresenceManager(nil)
	hub.SetPresenceManager(pm)

	validator := &mockConnValidator{
		connected: map[string]bool{
			aliceNx + ":" + charlieBlockedNx: true,
			// bobPendingNx is NOT accepted/connected
		},
		blocked: map[string]bool{
			aliceNx + ":" + charlieBlockedNx: true,
		},
	}
	hub.SetConnectionValidator(validator)

	ctx := context.Background()
	_ = pm.SetPresenceWithOfflineMode(ctx, aliceNx, wire.PresenceStatus_PRESENCE_ONLINE, 0, DefaultPresenceTTL)

	// Unconnected / Pending peer must see neither online status nor last_seen_ms
	isOnline, _, _, allowed := hub.QueryPeerPresenceHTTP(ctx, bobPendingNx, aliceNx)
	if isOnline || allowed {
		t.Fatalf("pending peer should never be allowed presence: isOnline=%v allowed=%v", isOnline, allowed)
	}
	if ls := hub.QueryPeerLastSeenMs(ctx, bobPendingNx, aliceNx); ls != 0 {
		t.Fatalf("pending peer should see last_seen_ms=0, got %d", ls)
	}

	// Blocked peer must also be denied
	isOnlineBlk, _, _, allowedBlk := hub.QueryPeerPresenceHTTP(ctx, charlieBlockedNx, aliceNx)
	if isOnlineBlk || allowedBlk {
		t.Fatalf("blocked peer should never be allowed presence: isOnline=%v allowed=%v", isOnlineBlk, allowedBlk)
	}
	if ls := hub.QueryPeerLastSeenMs(ctx, charlieBlockedNx, aliceNx); ls != 0 {
		t.Fatalf("blocked peer should see last_seen_ms=0, got %d", ls)
	}
}

func TestBidirectionalReciprocityForLastSeenAndOnline(t *testing.T) {
	aliceNx := "NX-ALICE-RECIP"
	bobNx := "NX-BOB-RECIP"

	pub, _, _ := ed25519.GenerateKey(rand.Reader)
	hub, _, cleanup := createTestHubWithAccount(t, aliceNx, hex.EncodeToString(pub), "dev_alice")
	defer cleanup()

	pm := NewPresenceManager(nil)
	hub.SetPresenceManager(pm)
	validator := &mockConnValidator{
		connected: map[string]bool{aliceNx + ":" + bobNx: true},
		blocked:   make(map[string]bool),
	}
	hub.SetConnectionValidator(validator)

	aliceSession := NewClientSession(hub, nil, aliceNx, "dev_alice")
	aliceSession.Authenticated = true
	hub.Register(aliceSession)

	bobSession := NewClientSession(hub, nil, bobNx, "dev_bob")
	bobSession.Authenticated = true
	hub.Register(bobSession)

	ctx := context.Background()
	_ = pm.SetPresenceWithOfflineMode(ctx, aliceNx, wire.PresenceStatus_PRESENCE_ONLINE, 0, DefaultPresenceTTL)
	_ = pm.SetPresenceWithOfflineMode(ctx, bobNx, wire.PresenceStatus_PRESENCE_ONLINE, 0, DefaultPresenceTTL)

	// Default policy: both see each other online & last_seen_ms
	bobOnlineForAlice, _, _, aliceAllowed := hub.QueryPeerPresenceHTTP(ctx, aliceNx, bobNx)
	if !bobOnlineForAlice || !aliceAllowed {
		t.Fatalf("expected Alice to see mutual online Bob by default")
	}

	// Alice hides Last Seen (NOBODY) and sets Online = SAME_AS_LAST_SEEN
	hub.SetPresencePrivacyPolicy(aliceNx, PresencePrivacyPolicy{
		LastSeenMode: LastSeenNobody,
		OnlineMode:   OnlineSameAsLastSeen,
	})

	// Bob cannot see Alice's online or Last Seen
	aliceOnlineForBob, _, _, bobAllowed := hub.QueryPeerPresenceHTTP(ctx, bobNx, aliceNx)
	if aliceOnlineForBob || bobAllowed {
		t.Fatalf("expected Bob NOT to see Alice when Alice set NOBODY+SAME_AS_LAST_SEEN, got online=%v allowed=%v", aliceOnlineForBob, bobAllowed)
	}
	if ls := hub.QueryPeerLastSeenMs(ctx, bobNx, aliceNx); ls != 0 {
		t.Fatalf("expected Bob last_seen_ms=0 for Alice, got %d", ls)
	}

	// Reciprocity: Alice ALSO cannot see Bob's online or Last Seen!
	bobOnlineForAliceAfter, _, _, aliceAllowedAfter := hub.QueryPeerPresenceHTTP(ctx, aliceNx, bobNx)
	if bobOnlineForAliceAfter || aliceAllowedAfter {
		t.Fatalf("reciprocity violated: Alice must NOT see Bob online when hiding her own, got online=%v allowed=%v", bobOnlineForAliceAfter, aliceAllowedAfter)
	}
	if ls := hub.QueryPeerLastSeenMs(ctx, aliceNx, bobNx); ls != 0 {
		t.Fatalf("reciprocity violated: Alice must see Bob last_seen_ms=0, got %d", ls)
	}

	// Saved contacts policy check on PresenceManager directly
	pm.SetPrivacyPolicy(bobNx, PresencePrivacyPolicy{
		LastSeenMode: LastSeenSavedContacts,
		OnlineMode:   OnlineSameAsLastSeen,
	})
	allowOnlNonContact, allowLsNonContact := pm.CanViewWithReciprocity(ctx, aliceNx, bobNx, false, true)
	if allowOnlNonContact || allowLsNonContact {
		t.Fatalf("expected saved-contacts check to deny non-contact")
	}

	// Clear Alice's channel then trigger RebroadcastPrivacyUpdate and verify HIDDEN without last_seen_ms is pushed to Alice
	for len(aliceSession.Send) > 0 {
		<-aliceSession.Send
	}
	hub.RebroadcastPrivacyUpdate(aliceNx)

	deadline := time.After(500 * time.Millisecond)
	sawReciprocalHiddenForBob := false
Loop:
	for {
		select {
		case raw := <-aliceSession.Send:
			if len(raw) > 0 && raw[0] == '{' {
				var evt map[string]interface{}
				if json.Unmarshal(raw, &evt) == nil && evt["type"] == "PACKET_PRESENCE_UPDATE" {
					if payload, ok := evt["payload"].(map[string]interface{}); ok && payload["nx_id"] == bobNx {
						if payload["status"] == "HIDDEN" && payload["is_online"] == false {
							if _, hasLastSeen := payload["last_seen_ms"]; !hasLastSeen {
								sawReciprocalHiddenForBob = true
								break Loop
							}
						}
					}
				}
			}
		case <-deadline:
			break Loop
		}
	}
	if !sawReciprocalHiddenForBob {
		t.Fatalf("expected RebroadcastPrivacyUpdate to push HIDDEN (without last_seen_ms) for Bob to Alice")
	}
}
