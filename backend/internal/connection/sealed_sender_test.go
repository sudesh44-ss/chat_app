package connection

import (
	"context"
	"testing"
	"time"

	"nexa/wire/internal/queue"
	"nexa/wire/internal/wire"
)

func TestSealedSenderGroupRouting_StripsSenderAndEnforcesMembership(t *testing.T) {
	buffer, _ := queue.NewRedisBufferWithConfig("", "localhost:6379", "", false)
	defer buffer.Close()
	hub := NewHub(buffer)
	groupProvider := NewInMemoryGroupProvider()
	hub.SetGroupProvider(groupProvider)

	ctx := context.Background()
	groupID := "GRP-SEALED-101"
	_ = groupProvider.AddMember(ctx, groupID, "NX-ALICE", "ADMIN")
	_ = groupProvider.AddMember(ctx, groupID, "NX-BOB", "MEMBER")

	alice := &ClientSession{
		Hub:           hub,
		NxId:          "NX-ALICE",
		DeviceId:      "dev_a",
		Send:          make(chan []byte, 10),
		Authenticated: true,
	}
	bob := &ClientSession{
		Hub:           hub,
		NxId:          "NX-BOB",
		DeviceId:      "dev_b",
		Send:          make(chan []byte, 10),
		Authenticated: true,
	}
	outsider := &ClientSession{
		Hub:           hub,
		NxId:          "NX-OUTSIDER",
		DeviceId:      "dev_o",
		Send:          make(chan []byte, 10),
		Authenticated: true,
	}
	hub.Register(alice)
	hub.Register(bob)
	hub.Register(outsider)

	// Non-member attempting to send sealed packet must be silently rejected
	outsiderPkt := &wire.NexaWirePacket{
		PacketId:      "sealed_out_1",
		Type:          wire.PacketType_PACKET_GROUP_SEALED_TEXT,
		RecipientNxId: groupID,
		GroupId:       groupID,
		Timestamp:     time.Now().UnixMilli(),
		Message:       &wire.EncryptedMessagePayload{Ciphertext: []byte(`{"body":"hijack"}`)},
	}
	rawOut, _ := outsiderPkt.Encode()
	hub.RouteDecodedPacket(outsider, outsiderPkt, rawOut)
	select {
	case <-bob.Send:
		t.Fatal("outsider must not be able to fan out sealed packets to group")
	case <-time.After(50 * time.Millisecond):
	}

	// Active member sends sealed group packet
	sealedPkt := &wire.NexaWirePacket{
		PacketId:      "sealed_msg_1",
		Type:          wire.PacketType_PACKET_GROUP_SEALED_TEXT,
		SenderNxId:    "NX-ALICE",
		RecipientNxId: groupID,
		GroupId:       groupID,
		Timestamp:     time.Now().UnixMilli(),
		Message:       &wire.EncryptedMessagePayload{Ciphertext: []byte(`{"v":"NX_SEALED_GROUP_V1","body":"hi"}`)},
	}
	raw, err := sealedPkt.Encode()
	if err != nil {
		t.Fatalf("encode failed: %v", err)
	}
	hub.RouteDecodedPacket(alice, sealedPkt, raw)

	// Sender gets server receipt ACK
	select {
	case ackRaw := <-alice.Send:
		ackPkt, err := wire.Decode(ackRaw)
		if err != nil {
			t.Fatalf("decode ack failed: %v", err)
		}
		if ackPkt.Ack == nil || ackPkt.Ack.Status != wire.AckStatus_ACK_SERVER_RECEIVED {
			t.Fatalf("expected ACK_SERVER_RECEIVED, got %+v", ackPkt.Ack)
		}
	case <-time.After(time.Second):
		t.Fatal("timed out waiting for sender server ACK")
	}

	// Member receives fanout with outer SenderNxId strictly redacted to "SEALED"
	select {
	case bobRaw := <-bob.Send:
		bobPkt, err := wire.Decode(bobRaw)
		if err != nil {
			t.Fatalf("decode bob packet failed: %v", err)
		}
		if bobPkt.Type != wire.PacketType_PACKET_GROUP_SEALED_TEXT {
			t.Fatalf("expected PACKET_GROUP_SEALED_TEXT, got %v", bobPkt.Type)
		}
		if bobPkt.SenderNxId != "SEALED" {
			t.Fatalf("expected redacted SenderNxId SEALED, got %q", bobPkt.SenderNxId)
		}
	case <-time.After(time.Second):
		t.Fatal("timed out waiting for sealed delivery to Bob")
	}
}
