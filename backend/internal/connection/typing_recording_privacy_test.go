package connection

import (
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"encoding/hex"
	"testing"
	"time"

	"nexa/wire/internal/wire"
)

func TestTypingAndRecordingRelay_1to1_Groups_AnonymousAdmin_AndPendingBlock(t *testing.T) {
	aliceNx := "NX-ALICE-TYP"
	bobNx := "NX-BOB-TYP"
	charliePendingNx := "NX-CHARLIE-PEND"
	groupID := "GRP-TYP-101"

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

	gp := NewInMemoryGroupProvider()
	_ = gp.AddMember(context.Background(), groupID, aliceNx, "ADMIN")
	_ = gp.AddMember(context.Background(), groupID, bobNx, "MEMBER")
	hub.SetGroupProvider(gp)

	aliceSess := NewClientSession(hub, nil, aliceNx, "dev_alice")
	aliceSess.Authenticated = true
	hub.Register(aliceSess)

	bobSess := NewClientSession(hub, nil, bobNx, "dev_bob")
	bobSess.Authenticated = true
	hub.Register(bobSess)

	charlieSess := NewClientSession(hub, nil, charliePendingNx, "dev_charlie")
	charlieSess.Authenticated = true
	hub.Register(charlieSess)

	// Drain initial connect events
	drainSession := func(s *ClientSession) {
		for len(s.Send) > 0 {
			<-s.Send
		}
	}
	drainSession(aliceSess)
	drainSession(bobSess)
	drainSession(charlieSess)

	// 1. 1-to-1 RECORDING_AUDIO packet reaches accepted Bob cleanly
	recPkt := &wire.NexaWirePacket{
		PacketId:      "typ_rec_1",
		Type:          wire.PacketType_PACKET_TYPING,
		SenderNxId:    aliceNx,
		RecipientNxId: bobNx,
		Timestamp:     time.Now().UnixMilli(),
		Typing: &wire.TypingPayload{
			ConversationId: "NX-ALICE-TYP_NX-BOB-TYP",
			IsTyping:       true,
			Action:         "RECORDING_AUDIO",
			IsGroup:        false,
		},
	}
	rawRec, err := recPkt.Encode()
	if err != nil {
		t.Fatalf("encode failed: %v", err)
	}
	hub.RouteDecodedPacket(aliceSess, recPkt, rawRec)

	select {
	case gotRaw := <-bobSess.Send:
		gotPkt, dErr := wire.Decode(gotRaw)
		if dErr != nil {
			t.Fatalf("decode failed: %v", dErr)
		}
		if gotPkt.Type != wire.PacketType_PACKET_TYPING || gotPkt.Typing == nil || gotPkt.Typing.Action != "RECORDING_AUDIO" {
			t.Fatalf("expected RECORDING_AUDIO packet, got %+v", gotPkt.Typing)
		}
	case <-time.After(300 * time.Millisecond):
		t.Fatal("expected accepted peer Bob to receive RECORDING_AUDIO typing packet")
	}

	// 2. Pending / unaccepted Charlie NEVER receives Alice's typing packet
	pendPkt := &wire.NexaWirePacket{
		PacketId:      "typ_pend_1",
		Type:          wire.PacketType_PACKET_TYPING,
		SenderNxId:    aliceNx,
		RecipientNxId: charliePendingNx,
		Timestamp:     time.Now().UnixMilli(),
		Typing: &wire.TypingPayload{
			ConversationId: "NX-ALICE-TYP_NX-CHARLIE-PEND",
			IsTyping:       true,
			Action:         "TYPING",
		},
	}
	rawPend, _ := pendPkt.Encode()
	hub.RouteDecodedPacket(aliceSess, pendPkt, rawPend)

	select {
	case <-charlieSess.Send:
		t.Fatal("pending peer Charlie must NEVER receive typing indicator")
	case <-time.After(100 * time.Millisecond):
	}

	// 3. Group typing with Anonymous Admin masking: sender NX-ID redacted to ANON_ADMIN & group title preserved
	hub.SetTypingMaskProvider(func(gid, nxId string) (bool, string) {
		if gid == groupID && nxId == aliceNx {
			return true, "NEXA Core"
		}
		return false, ""
	})

	grpPkt := &wire.NexaWirePacket{
		PacketId:      "typ_grp_1",
		Type:          wire.PacketType_PACKET_TYPING,
		SenderNxId:    aliceNx,
		RecipientNxId: groupID,
		GroupId:       groupID,
		Timestamp:     time.Now().UnixMilli(),
		Typing: &wire.TypingPayload{
			ConversationId: groupID,
			IsTyping:       true,
			Action:         "TYPING",
			IsGroup:        true,
		},
	}
	rawGrp, _ := grpPkt.Encode()
	hub.RouteDecodedPacket(aliceSess, grpPkt, rawGrp)

	select {
	case gotRaw := <-bobSess.Send:
		gotPkt, dErr := wire.Decode(gotRaw)
		if dErr != nil {
			t.Fatalf("decode failed: %v", dErr)
		}
		if gotPkt.SenderNxId != "ANON_ADMIN" {
			t.Fatalf("expected anonymous admin SenderNxId=ANON_ADMIN, got %q", gotPkt.SenderNxId)
		}
		if gotPkt.Typing == nil || !gotPkt.Typing.IsGroup || gotPkt.Typing.SenderDisplayName != "NEXA Core" {
			t.Fatalf("expected group typing with masked display name NEXA Core, got %+v", gotPkt.Typing)
		}
	case <-time.After(300 * time.Millisecond):
		t.Fatal("expected group member Bob to receive masked typing packet")
	}
}

func TestTypingPrivacyReciprocity_DefaultOnAndToggleOff(t *testing.T) {
	aliceNx := "NX-ALICE-TRECIP"
	bobNx := "NX-BOB-TRECIP"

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

	if !hub.GetTypingPrivacy(aliceNx) || !hub.GetTypingPrivacy(bobNx) {
		t.Fatal("expected TypingPrivacy to default to true (ON)")
	}

	aliceSess := NewClientSession(hub, nil, aliceNx, "dev_alice")
	aliceSess.Authenticated = true
	hub.Register(aliceSess)

	bobSess := NewClientSession(hub, nil, bobNx, "dev_bob")
	bobSess.Authenticated = true
	hub.Register(bobSess)

	for len(aliceSess.Send) > 0 {
		<-aliceSess.Send
	}
	for len(bobSess.Send) > 0 {
		<-bobSess.Send
	}

	// Alice turns OFF Typing & Recording Indicators
	hub.SetTypingPrivacy(aliceNx, false)

	// 1) Alice cannot send typing to Bob
	aliceToBob := &wire.NexaWirePacket{
		PacketId:      "typ_a2b",
		Type:          wire.PacketType_PACKET_TYPING,
		SenderNxId:    aliceNx,
		RecipientNxId: bobNx,
		Timestamp:     time.Now().UnixMilli(),
		Typing:        &wire.TypingPayload{ConversationId: "c1", IsTyping: true, Action: "TYPING"},
	}
	rawA2B, _ := aliceToBob.Encode()
	hub.RouteDecodedPacket(aliceSess, aliceToBob, rawA2B)
	select {
	case <-bobSess.Send:
		t.Fatal("expected Alice's typing packet to be dropped when Alice disabled typing indicators")
	case <-time.After(80 * time.Millisecond):
	}

	// 2) Reciprocity: Bob's typing is ALSO hidden from Alice
	bobToAlice := &wire.NexaWirePacket{
		PacketId:      "typ_b2a",
		Type:          wire.PacketType_PACKET_TYPING,
		SenderNxId:    bobNx,
		RecipientNxId: aliceNx,
		Timestamp:     time.Now().UnixMilli(),
		Typing:        &wire.TypingPayload{ConversationId: "c1", IsTyping: true, Action: "TYPING"},
	}
	rawB2A, _ := bobToAlice.Encode()
	hub.RouteDecodedPacket(bobSess, bobToAlice, rawB2A)
	select {
	case <-aliceSess.Send:
		t.Fatal("reciprocity violated: Alice must NOT receive Bob's typing when Alice turned typing indicators OFF")
	case <-time.After(80 * time.Millisecond):
	}
}
