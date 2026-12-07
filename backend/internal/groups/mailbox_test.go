package groups

import (
	"fmt"
	"testing"
	"time"
)

func mailboxRecipients(count int, prefix string) []string {
	out := make([]string, 0, count)
	for i := 0; i < count; i++ {
		out = append(out, fmt.Sprintf("%s-%03d", prefix, i))
	}
	return out
}

func TestGroupMailboxStoresSingleCiphertextRowForManyMembers(t *testing.T) {
	mb := NewGroupMailbox()
	active := append([]string{"NX-SENDER"}, mailboxRecipients(200, "NX-MEMBER")...)
	ciphertext := []byte("one-sender-key-ciphertext-for-200-members")

	msg, err := mb.Enqueue("gmsg_1", "GRP-500", "NX-SENDER", ciphertext, active)
	if err != nil {
		t.Fatalf("enqueue failed: %v", err)
	}
	if got := len(msg.ActiveMembers); got != 200 {
		t.Fatalf("expected 200 recipients (sender excluded), got %d", got)
	}

	// Exactly ONE ciphertext row regardless of the 200 offline members.
	stats := mb.Stats()
	if stats.CiphertextRows != 1 {
		t.Fatalf("expected 1 ciphertext row, got %d", stats.CiphertextRows)
	}

	// Every offline member reads the same single row through its own cursor.
	for _, member := range []string{"NX-MEMBER-000", "NX-MEMBER-099", "NX-MEMBER-199"} {
		pending := mb.PendingForMember("GRP-500", member)
		if len(pending) != 1 {
			t.Fatalf("%s expected 1 pending message, got %d", member, len(pending))
		}
		if string(pending[0].Ciphertext) != string(ciphertext) {
			t.Fatalf("%s received mismatched ciphertext", member)
		}
	}

	// Member 0 ACKs -> only that member's cursor advances.
	done, err := mb.AckDelivery("gmsg_1", "NX-MEMBER-000")
	if err != nil || done {
		t.Fatalf("unexpected ack result done=%v err=%v", done, err)
	}
	if pending := mb.PendingForMember("GRP-500", "NX-MEMBER-000"); len(pending) != 0 {
		t.Fatalf("acked member still has pending rows")
	}
	if pending := mb.PendingForMember("GRP-500", "NX-MEMBER-001"); len(pending) != 1 {
		t.Fatalf("unacked member lost its pending row")
	}

	// Once ALL recipients ACK, the single ciphertext row is deleted.
	for i := 0; i < 200; i++ {
		member := fmt.Sprintf("NX-MEMBER-%03d", i)
		_, err := mb.AckDelivery("gmsg_1", member)
		if err != nil {
			t.Fatalf("ack %s failed: %v", member, err)
		}
	}
	if stats := mb.Stats(); stats.CiphertextRows != 0 {
		t.Fatalf("expected ciphertext row deletion after all ACKs, got %d", stats.CiphertextRows)
	}
}

func TestGroupMailboxRejectsNonRecipientAndExpiresAfter20Days(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	mb := NewGroupMailbox()
	mb.now = func() time.Time { return now }

	if _, err := mb.Enqueue("gmsg_2", "GRP-TTL", "NX-SENDER", []byte("ct"), []string{"NX-SENDER", "NX-BOB"}); err != nil {
		t.Fatalf("enqueue failed: %v", err)
	}
	if _, err := mb.AckDelivery("gmsg_2", "NX-STRANGER"); err != ErrMailboxNotRecipient {
		t.Fatalf("expected ErrMailboxNotRecipient, got %v", err)
	}
	if _, err := mb.AckDelivery("gmsg_2", "NX-SENDER"); err != ErrMailboxNotRecipient {
		t.Fatalf("sender must not be treated as a recipient, got %v", err)
	}
	if _, err := mb.AckDelivery("missing", "NX-BOB"); err != ErrMailboxMessageNotFound {
		t.Fatalf("expected ErrMailboxMessageNotFound, got %v", err)
	}

	now = now.Add(GroupEphemeralTTL + time.Second)
	if purged := mb.PurgeExpired(); purged != 1 {
		t.Fatalf("expected 1 expired ciphertext purge, got %d", purged)
	}
	if mb.GetMessage("gmsg_2") != nil {
		t.Fatalf("expired ciphertext still readable")
	}
}

func TestGroupMailboxAggregateReadReceipts(t *testing.T) {
	mb := NewGroupMailbox()
	if _, err := mb.Enqueue("gmsg_3", "GRP-READ", "NX-SENDER", []byte("ct"), []string{"NX-BOB", "NX-CAROL"}); err != nil {
		t.Fatalf("enqueue failed: %v", err)
	}
	if count, err := mb.AckRead("gmsg_3", "NX-BOB"); err != nil || count != 1 {
		t.Fatalf("expected read count 1, got %d err=%v", count, err)
	}
	if count, err := mb.AckRead("gmsg_3", "NX-CAROL"); err != nil || count != 2 {
		t.Fatalf("expected read count 2, got %d err=%v", count, err)
	}
	// Privacy: aggregate count only, no identity list exposed by the count accessor.
	if msg := mb.GetMessage("gmsg_3"); msg.ReadCount() != 2 || msg.DeliveredCount() != 0 {
		t.Fatalf("unexpected aggregate receipt state: read=%d delivered=%d", msg.ReadCount(), msg.DeliveredCount())
	}
}

func TestGroupMediaReferenceCountedDeletion(t *testing.T) {
	mb := NewGroupMailbox()
	ref, err := mb.RegisterMedia(
		"r2_grp_video_1", "GRP-500", "aabbccddeeff00112233445566778899aabbccddeeff00112233445566778899",
		"NX-SENDER",
		[]string{"NX-SENDER", "NX-BOB", "NX-CAROL", "NX-DAVE"},
	)
	if err != nil {
		t.Fatalf("register media failed: %v", err)
	}
	if ref.RemainingDownloads != 3 || ref.TotalRecipients != 3 {
		t.Fatalf("expected 3 recipient slots, got remaining=%d total=%d", ref.RemainingDownloads, ref.TotalRecipients)
	}

	// Sender already owns the vault copy -> cannot consume a slot.
	if _, _, err := mb.RecordMediaDownload("r2_grp_video_1", "NX-SENDER"); err != ErrMailboxNotRecipient {
		t.Fatalf("expected sender rejection, got %v", err)
	}

	del, remaining, err := mb.RecordMediaDownload("r2_grp_video_1", "NX-BOB")
	if err != nil || del || remaining != 2 {
		t.Fatalf("first download: delete=%v remaining=%d err=%v", del, remaining, err)
	}
	// Idempotent double tap must not decrement twice.
	del, remaining, err = mb.RecordMediaDownload("r2_grp_video_1", "NX-BOB")
	if err != nil || del || remaining != 2 {
		t.Fatalf("duplicate download: delete=%v remaining=%d err=%v", del, remaining, err)
	}
	if _, remaining, _ = mb.RecordMediaDownload("r2_grp_video_1", "NX-CAROL"); remaining != 1 {
		t.Fatalf("expected 1 remaining, got %d", remaining)
	}
	del, remaining, err = mb.RecordMediaDownload("r2_grp_video_1", "NX-DAVE")
	if err != nil || !del || remaining != 0 {
		t.Fatalf("final download must delete: delete=%v remaining=%d err=%v", del, remaining, err)
	}
	if got := mb.GetMedia("r2_grp_video_1"); got.RemainingDownloads != 0 {
		t.Fatalf("ref counter not persisted: %d", got.RemainingDownloads)
	}
}

func TestGroupMediaValidationIdempotentRegistrationAndExpiry(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	mb := NewGroupMailbox()
	mb.now = func() time.Time { return now }

	if _, err := mb.RegisterMedia("obj", "GRP", "not-a-sha", "NX-SENDER", []string{"NX-BOB"}); err != ErrInvalidMediaRef {
		t.Fatalf("expected invalid sha rejection, got %v", err)
	}
	if _, err := mb.RegisterMedia("obj", "GRP", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "NX-SENDER", []string{"NX-SENDER"}); err != ErrInvalidMediaRef {
		t.Fatalf("expected no-recipient rejection, got %v", err)
	}

	sha := "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
	first, err := mb.RegisterMedia("obj-1", "GRP", sha, "NX-SENDER", []string{"NX-SENDER", "NX-BOB"})
	if err != nil {
		t.Fatalf("register failed: %v", err)
	}
	second, err := mb.RegisterMedia("obj-1", "GRP", sha, "NX-SENDER", []string{"NX-SENDER", "NX-BOB"})
	if err != nil || second.RemainingDownloads != first.RemainingDownloads {
		t.Fatalf("idempotent registration changed state: %+v err=%v", second, err)
	}
	if stats := mb.Stats(); stats.MediaRows != 1 {
		t.Fatalf("expected 1 media row, got %d", stats.MediaRows)
	}

	if _, _, err := mb.RecordMediaDownload("missing-obj", "NX-BOB"); err != ErrMediaRefNotFound {
		t.Fatalf("expected ErrMediaRefNotFound, got %v", err)
	}

	now = now.Add(GroupEphemeralTTL + time.Minute)
	if purged := mb.PurgeExpiredMedia(); purged != 1 {
		t.Fatalf("expected 1 media purge, got %d", purged)
	}
	if mb.GetMedia("obj-1") != nil {
		t.Fatalf("expired media ref still readable")
	}
}
