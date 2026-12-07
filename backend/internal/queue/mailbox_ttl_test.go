package queue

import (
	"testing"
	"time"
)

func TestOfflineMailboxRetainsForTwentyDays(t *testing.T) {
	// 20-day (480h) ephemeral mailbox: an offline recipient can come back weeks later and still
	// receive the queued ciphertext. A delivery ACK deletes the record immediately, long before TTL.
	if DefaultTTL != 20*24*time.Hour {
		t.Fatalf("expected 480h mailbox retention, got %v", DefaultTTL)
	}
	if DefaultTTL != 480*time.Hour {
		t.Fatalf("expected exactly 480h, got %v", DefaultTTL)
	}
}
