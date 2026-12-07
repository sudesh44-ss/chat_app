package connection

import (
	"context"
	"fmt"
	"testing"
	"time"

	"nexa/wire/internal/queue"
	"nexa/wire/internal/wire"
)

func TestNexaGroupControlAndStatusPackets_RoutingAndRoundtrip(t *testing.T) {
	buffer, _ := queue.NewRedisBufferWithConfig("", "localhost:6379", "", false)
	defer buffer.Close()
	hub := NewHub(buffer)
	gp := NewInMemoryGroupProvider()
	hub.SetGroupProvider(gp)

	ctx := context.Background()
	groupID := "GRP-NEXA-27"
	_ = gp.AddMember(ctx, groupID, "NX-ALICE", "ADMIN")
	_ = gp.AddMember(ctx, groupID, "NX-BOB", "MEMBER")

	alice := &ClientSession{Hub: hub, NxId: "NX-ALICE", DeviceId: "da", Send: make(chan []byte, 10), Authenticated: true}
	bob := &ClientSession{Hub: hub, NxId: "NX-BOB", DeviceId: "db", Send: make(chan []byte, 10), Authenticated: true}
	hub.Register(alice)
	hub.Register(bob)

	for _, pt := range []wire.PacketType{
		wire.PacketType_PACKET_GROUP_EXPENSE_SETTLE,
		wire.PacketType_PACKET_GROUP_TASK_TOGGLE,
		wire.PacketType_PACKET_GROUP_CONSENSUS_SIGN,
	} {
		pkt := &wire.NexaWirePacket{
			PacketId:      fmt.Sprintf("ctrl_%d", pt),
			Type:          pt,
			SenderNxId:    "NX-ALICE",
			RecipientNxId: groupID,
			GroupId:       groupID,
			Timestamp:     time.Now().UnixMilli(),
			Message:       &wire.EncryptedMessagePayload{Ciphertext: []byte(`{"ok":true}`)},
		}
		raw, err := pkt.Encode()
		if err != nil {
			t.Fatalf("encode %v failed: %v", pt, err)
		}
		hub.RouteDecodedPacket(alice, pkt, raw)

		select {
		case gotRaw := <-bob.Send:
			gotPkt, err := wire.Decode(gotRaw)
			if err != nil || gotPkt.Type != pt {
				t.Fatalf("expected %v forwarded to Bob, got %v err=%v", pt, gotPkt.Type, err)
			}
		case <-time.After(time.Second):
			t.Fatalf("timed out waiting for %v delivery", pt)
		}
	}

	// 1-to-1 Status Viewed ACK routing
	viewAck := &wire.NexaWirePacket{
		PacketId:      "st_ack_1",
		Type:          wire.PacketType_PACKET_STATUS_VIEWED_ACK,
		SenderNxId:    "NX-BOB",
		RecipientNxId: "NX-ALICE",
		Timestamp:     time.Now().UnixMilli(),
		Message:       &wire.EncryptedMessagePayload{Ciphertext: []byte(`{"status_id":"st1"}`)},
	}
	rawAck, _ := viewAck.Encode()
	hub.RouteDecodedPacket(bob, viewAck, rawAck)
	select {
	case got := <-alice.Send:
		dec, err := wire.Decode(got)
		if err != nil || dec.Type != wire.PacketType_PACKET_STATUS_VIEWED_ACK {
			t.Fatalf("expected PACKET_STATUS_VIEWED_ACK for Alice, got %+v err=%v", dec, err)
		}
	case <-time.After(time.Second):
		t.Fatal("timed out waiting for status view ack")
	}
}
