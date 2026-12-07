package groups

import "testing"

func TestGovernanceStoreEpochIsMonotonicAndRejectsStale(t *testing.T) {
	store := NewGovernanceStore()
	if store.Epoch("GRP-1") != 0 {
		t.Fatal("a fresh group starts at epoch 0")
	}
	first := store.BumpEpoch("GRP-1")
	second := store.BumpEpoch("GRP-1")
	if first != 1 || second != 2 {
		t.Fatalf("expected epochs 1,2 got %d,%d", first, second)
	}
	if !store.RequireEpoch("GRP-1", 0) {
		t.Fatal("an omitted epoch (legacy client) is accepted")
	}
	if store.RequireEpoch("GRP-1", 1) {
		t.Fatal("a stale epoch must be rejected")
	}
	if !store.RequireEpoch("GRP-1", 2) {
		t.Fatal("the current epoch must be accepted")
	}
	if store.BumpEpoch("GRP-2") != 1 {
		t.Fatal("epochs are per group")
	}
}

func TestGovernanceStoreInviteRotationInvalidatesLeakedToken(t *testing.T) {
	store := NewGovernanceStore()
	leaked, err := RotateInviteToken()
	if err != nil {
		t.Fatalf("RotateInviteToken: %v", err)
	}
	store.SetInvite("GRP-1", leaked)
	if !store.InviteAccepts("GRP-1", leaked) {
		t.Fatal("the freshly set token must validate")
	}
	fresh, err := RotateInviteToken()
	if err != nil {
		t.Fatalf("RotateInviteToken: %v", err)
	}
	store.SetInvite("GRP-1", fresh)
	if store.InviteAccepts("GRP-1", leaked) {
		t.Fatal("the leaked token must stop working after a reset")
	}
	if !store.InviteAccepts("GRP-1", fresh) {
		t.Fatal("the rotated token must validate")
	}
	if store.InviteAccepts("GRP-UNKNOWN", leaked) {
		t.Fatal("groups without a stored token accept nothing")
	}
}

func TestGovernanceStoreApprovalQueue(t *testing.T) {
	store := NewGovernanceStore()
	if store.RequiresApproval("GRP-1") {
		t.Fatal("approval is off by default")
	}
	store.SetRequiresApproval("GRP-1", true)
	if !store.RequiresApproval("GRP-1") {
		t.Fatal("approval toggle must persist")
	}
	store.AddPending("GRP-1", "NX-SPAM1")
	store.AddPending("GRP-1", "NX-SPAM2")
	store.AddPending("GRP-1", "")
	if got := len(store.PendingJoins("GRP-1")); got != 2 {
		t.Fatalf("expected 2 pending joiners, got %d", got)
	}
	store.RemovePending("GRP-1", "NX-SPAM1")
	if got := len(store.PendingJoins("GRP-1")); got != 1 {
		t.Fatalf("expected 1 pending joiner after approval, got %d", got)
	}
}

func TestGovernanceStoreReadWatermarksAreO1AndForwardOnly(t *testing.T) {
	store := NewGovernanceStore()
	store.MarkDelivered("GRP-1", "NX-A", 10)
	store.MarkDelivered("GRP-1", "NX-B", 7)
	store.MarkRead("GRP-1", "NX-A", 8)

	delivered, read := store.ReceiptCounts("GRP-1", 7)
	if delivered != 2 || read != 1 {
		t.Fatalf("seq 7: expected delivered=2 read=1, got %d/%d", delivered, read)
	}
	delivered, read = store.ReceiptCounts("GRP-1", 9)
	if delivered != 1 || read != 0 {
		t.Fatalf("seq 9: expected delivered=1 read=0, got %d/%d", delivered, read)
	}

	// Watermarks never move backwards (out-of-order receipt delivery).
	store.MarkDelivered("GRP-1", "NX-A", 3)
	delivered, _ = store.ReceiptCounts("GRP-1", 10)
	if delivered != 1 {
		t.Fatalf("regression watermark must be ignored, delivered=%d", delivered)
	}

	// A read implies delivery.
	store.MarkRead("GRP-1", "NX-C", 12)
	delivered, read = store.ReceiptCounts("GRP-1", 12)
	if delivered != 1 || read != 1 {
		t.Fatalf("read implies delivered: got %d/%d", delivered, read)
	}
}

func TestGovernanceStoreForgetMemberScrubsState(t *testing.T) {
	store := NewGovernanceStore()
	store.AddPending("GRP-1", "NX-GONE")
	store.MarkRead("GRP-1", "NX-GONE", 42)

	store.ForgetMember("GRP-1", "NX-GONE")

	if got := len(store.PendingJoins("GRP-1")); got != 0 {
		t.Fatalf("pending join must be purged, got %d", got)
	}
	delivered, read := store.ReceiptCounts("GRP-1", 42)
	if delivered != 0 || read != 0 {
		t.Fatalf("watermarks must be purged, got %d/%d", delivered, read)
	}
}
