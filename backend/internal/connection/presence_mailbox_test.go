package connection

import (
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"testing"
	"time"

	"nexa/wire/internal/wire"
	"nexa/wire/internal/queue"
)

func TestHubPresenceBroadcastQueryAndOfflineMailboxHTTP(t *testing.T) {
	aliceNx := "NX-ALICE-PM"
	bobNx := "NX-BOB-PM"

	pub, _, _ := ed25519.GenerateKey(rand.Reader)
	pubHex := hex.EncodeToString(pub)

	hub, _, cleanup := createTestHubWithAccount(t, aliceNx, pubHex, "dev_alice")
	defer cleanup()

	// Offline mailbox requires a queue buffer (main.go always provides one).
	buffer, bufErr := queue.NewRedisBufferWithConfig("", "localhost:6379", "", false)
	if bufErr != nil {
		t.Fatalf("failed to create queue buffer: %v", bufErr)
	}
	hub.buffer = buffer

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

	// Drain async connect sync packets and verify Alice receives Bob ONLINE notification
	seenBobOnline := false
	deadline := time.After(500 * time.Millisecond)
DrainLoop:
	for {
		select {
		case raw := <-aliceSession.Send:
			if len(raw) > 0 && raw[0] == '{' {
				var evt map[string]interface{}
				if json.Unmarshal(raw, &evt) == nil && evt["type"] == "PACKET_PRESENCE_UPDATE" {
					if payload, ok := evt["payload"].(map[string]interface{}); ok {
						if payload["nx_id"] == bobNx && payload["is_online"] == true {
							seenBobOnline = true
							break DrainLoop
						}
					}
				}
			}
		case <-deadline:
			break DrainLoop
		}
	}
	if !seenBobOnline {
		t.Fatalf("expected Alice to receive PACKET_PRESENCE_UPDATE ONLINE when mutual peer Bob connected")
	}

	// Drain any remaining queued messages from channels before querying
	for len(aliceSession.Send) > 0 {
		<-aliceSession.Send
	}

	// Query Bob presence via PACKET_PRESENCE_QUERY
	queryPkt := &wire.NexaWirePacket{
		PacketId:      "q_presence_1",
		Type:          wire.PacketType_PACKET_PRESENCE_QUERY,
		SenderNxId:    aliceNx,
		RecipientNxId: bobNx,
		Timestamp:     time.Now().UnixMilli(),
		Presence: &wire.PresencePayload{
			NxId:      bobNx,
			Timestamp: time.Now().UnixMilli(),
		},
	}
	qRaw, _ := queryPkt.Encode()
	hub.RouteDecodedPacket(aliceSession, queryPkt, qRaw)

	gotQueryResp := false
	select {
	case raw := <-aliceSession.Send:
		if len(raw) > 0 && raw[0] != '{' {
			if decoded, err := wire.Decode(raw); err == nil && decoded.Type == wire.PacketType_PACKET_PRESENCE {
				if decoded.Presence != nil && decoded.Presence.NxId == bobNx && decoded.Presence.Status == wire.PresenceStatus_PRESENCE_ONLINE {
					gotQueryResp = true
				}
			}
		}
	case <-time.After(300 * time.Millisecond):
	}
	if !gotQueryResp {
		t.Fatalf("expected PACKET_PRESENCE_QUERY to immediately return ONLINE presence packet")
	}

	// Unregister Bob -> buffers offline packet + broadcasts OFFLINE
	hub.Unregister(bobSession)

	msgPkt := &wire.NexaWirePacket{
		PacketId:      "offline_pull_pkt_1",
		Type:          wire.PacketType_PACKET_MESSAGE,
		SenderNxId:    aliceNx,
		RecipientNxId: bobNx,
		Timestamp:     time.Now().UnixMilli(),
		Message: &wire.EncryptedMessagePayload{
			ConversationSeq: 1,
			Ciphertext:      []byte("missed_while_killed"),
			Nonce:           []byte("nonce_1234567890123456"),
			AuthTag:         []byte("tag_123456789012"),
		},
	}
	mRaw, _ := msgPkt.Encode()
	hub.RouteDecodedPacket(aliceSession, msgPkt, mRaw)

	pending, err := hub.ClaimPendingForHTTP(context.Background(), bobNx, 20)
	if err != nil {
		t.Fatalf("ClaimPendingForHTTP failed: %v", err)
	}
	if len(pending) != 1 {
		t.Fatalf("expected 1 buffered offline packet in mailbox, got %d", len(pending))
	}
	decodedRaw, decErr := base64.StdEncoding.DecodeString(pending[0].PayloadB64)
	if decErr != nil {
		t.Fatalf("base64 decode failed: %v", decErr)
	}
	decodedMsg, wErr := wire.Decode(decodedRaw)
	if wErr != nil || decodedMsg.PacketId != "offline_pull_pkt_1" {
		t.Fatalf("unexpected claimed packet: err=%v pkt=%v", wErr, decodedMsg)
	}

	acked, ackErr := hub.AckPendingForHTTP(context.Background(), bobNx, []string{pending[0].ID})
	if ackErr != nil || acked != 1 {
		t.Fatalf("expected 1 acked mailbox packet, got %d (err=%v)", acked, ackErr)
	}

	remaining, _ := hub.ClaimPendingForHTTP(context.Background(), bobNx, 20)
	if len(remaining) != 0 {
		t.Fatalf("expected 0 remaining mailbox packets after ACK, got %d", len(remaining))
	}
}
