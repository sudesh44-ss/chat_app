package queue

import (
	"testing"
	"time"
)

// The offline mailbox must survive a receiver that is asleep/offline for the whole 20-day window.
// Retention is time based only: redelivery attempts (e.g. the client crashed between pull and ACK,
// or its socket dropped mid-ack) must never delete a still-valid message.
func TestShouldPurge_OnlyWhenPastTtl(t *testing.T) {
	now := time.Now().Unix()
	twentyDays := int64(DefaultTTL / time.Second)

	fresh := QueueEntry{ExpiresAt: now + twentyDays, DeliveryAttempts: 0}
	if shouldPurge(fresh, now) {
		t.Fatal("a fresh mailbox entry must never be purged")
	}

	retried := QueueEntry{ExpiresAt: now + twentyDays, DeliveryAttempts: MaxDeliveryAttempts + 50}
	if shouldPurge(retried, now) {
		t.Fatalf("delivery attempts must not purge a message inside the 20-day window (attempts=%d)", retried.DeliveryAttempts)
	}

	expired := QueueEntry{ExpiresAt: now - 1, DeliveryAttempts: 0}
	if !shouldPurge(expired, now) {
		t.Fatal("an entry past its TTL must be purged")
	}

	// Entries without an absolute expiry only live as long as the Redis key TTL.
	if shouldPurge(QueueEntry{ExpiresAt: 0}, now) {
		t.Fatal("no absolute expiry is not the same as expired")
	}
}

func TestNormaliseExpiry_DefaultsToTwentyDays(t *testing.T) {
	if got := normaliseExpiry(0); got < time.Now().Add(DefaultTTL-time.Minute).Unix() {
		t.Fatalf("enqueue without an explicit expiry must default to 20 days, got %d", got)
	}
	explicit := time.Now().Add(time.Hour).Unix()
	if got := normaliseExpiry(explicit); got != explicit {
		t.Fatalf("explicit expiry must be preserved: got %d want %d", got, explicit)
	}
}

// An ACK must delete the record immediately, long before the 20-day TTL.
func TestAcknowledgeDeletesBeforeTtl(t *testing.T) {
	rb, err := NewRedisBufferWithConfig("", "localhost:6379", "", false)
	if err != nil {
		t.Fatalf("Failed to initialize dev buffer: %v", err)
	}
	defer rb.Close()

	ctx := t.Context()
	queueKey := "NX-MAILBOX-ACK-TEST"
	msgID := "msg_ack_before_ttl"

	if err := rb.Enqueue(ctx, queueKey, msgID, []byte("ciphertext"), 0); err != nil {
		t.Fatalf("Enqueue: %v", err)
	}
	acked, err := rb.Acknowledge(ctx, queueKey, msgID)
	if err != nil {
		t.Fatalf("Acknowledge: %v", err)
	}
	if !acked {
		t.Fatal("expected the queued message to be acked")
	}
	pending, inFlight, metricsErr := rb.GetQueueMetrics(ctx, queueKey)
	if metricsErr != nil {
		t.Fatalf("GetQueueMetrics: %v", metricsErr)
	}
	if pending != 0 || inFlight != 0 {
		t.Fatalf("acked message must be gone immediately, pending=%d inFlight=%d", pending, inFlight)
	}
}
