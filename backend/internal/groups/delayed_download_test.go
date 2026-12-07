package groups

import (
	"encoding/json"
	"fmt"
	"net/http"
	"testing"
	"time"

	"nexa/wire/internal/identity"
)

const testMediaSHA = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"

func mediaMemberIDs(prefix string, count int) []string {
	out := make([]string, 0, count)
	for i := 0; i < count; i++ {
		out = append(out, fmt.Sprintf("%s-%02d", prefix, i))
	}
	return out
}

// Scenario #1: 50 members, 10 download immediately, 15 download on day 8, 25 never do. The blob is
// kept for every download inside the window and only deleted when the hard 20-day TTL expires.
func TestGroupMediaFiftyMembersPartialDownloadsAndTtlDelete(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	mb := NewGroupMailbox()
	mb.now = func() time.Time { return now }

	sender := "NX-ADMIN"
	recipients := mediaMemberIDs("NX-M", 50)
	all := append([]string{sender}, recipients...)
	ref, err := mb.RegisterMediaWithTransfer("r2_obj_50", "GRP-50", testMediaSHA, sender, "tr-50", all)
	if err != nil {
		t.Fatalf("register failed: %v", err)
	}
	if ref.TotalRecipients != 50 || ref.RemainingDownloads != 50 {
		t.Fatalf("expected 50 recipient slots, got total=%d remaining=%d", ref.TotalRecipients, ref.RemainingDownloads)
	}

	// Day 1: 10 members download.
	for _, member := range recipients[:10] {
		deleteNow, remaining, err := mb.RecordMediaDownload("r2_obj_50", member)
		if err != nil || deleteNow {
			t.Fatalf("day1 download %s: delete=%v remaining=%d err=%v", member, deleteNow, remaining, err)
		}
	}
	if got := mb.GetMedia("r2_obj_50"); got == nil || got.RemainingDownloads != 40 {
		t.Fatalf("expected 40 pending after day 1, got %+v", got)
	}

	// Day 8: 15 more download while the sender is offline (no sender involvement at all).
	now = now.Add(8 * 24 * time.Hour)
	for _, member := range recipients[10:25] {
		deleteNow, remaining, err := mb.RecordMediaDownload("r2_obj_50", member)
		if err != nil || deleteNow {
			t.Fatalf("day8 download %s: delete=%v remaining=%d err=%v", member, deleteNow, remaining, err)
		}
	}
	if got := mb.GetMedia("r2_obj_50"); got == nil || got.RemainingDownloads != 25 {
		t.Fatalf("expected 25 pending after day 8, got %+v", got)
	}
	if purged := mb.PurgeExpiredMediaIDs(); len(purged) != 0 {
		t.Fatalf("blob must not be purged inside the 20-day window: %v", purged)
	}

	// Day 20 + 1 minute: the remaining 25 never downloaded -> hard TTL delete.
	now = now.Add(12*24*time.Hour + time.Minute)
	purged := mb.PurgeExpiredMediaIDs()
	if len(purged) != 1 || purged[0] != "r2_obj_50" {
		t.Fatalf("expected TTL purge of r2_obj_50, got %v", purged)
	}
	// All 25 downloads already happened, so a seeder tombstone survives for post-TTL P2P pulls.
	seeders, err := mb.MediaSeedersByTransfer("GRP-50", "tr-50", recipients[30])
	if err != nil {
		t.Fatalf("seeder lookup after TTL failed: %v", err)
	}
	if seeders.AvailableInBuffer {
		t.Fatalf("expired blob must not report available_in_buffer")
	}
	if len(seeders.Seeders) != 26 { // sender + 25 downloaders, requester excluded
		t.Fatalf("expected 26 seeders (sender + 25 downloaders), got %d: %v", len(seeders.Seeders), seeders.Seeders)
	}
}

// Scenario #8: an eligible recipient re-downloads after the blob was deleted; the metadata row still
// resolves peers for a silent P2P pull.
func TestGroupMediaSeederLookupAfterImmediateDelete(t *testing.T) {
	mb := NewGroupMailbox()
	_, err := mb.RegisterMediaWithTransfer("r2_obj_8", "GRP-8", testMediaSHA, "NX-ALICE", "tr-8",
		[]string{"NX-ALICE", "NX-BOB", "NX-CAROL"})
	if err != nil {
		t.Fatalf("register failed: %v", err)
	}
	if _, _, err := mb.RecordMediaDownload("r2_obj_8", "NX-BOB"); err != nil {
		t.Fatalf("bob download failed: %v", err)
	}
	// The receiver already purged its local copy and taps Download again, still inside TTL.
	seeders, err := mb.MediaSeeders("GRP-8", "r2_obj_8", "NX-BOB")
	if err != nil {
		t.Fatalf("seeder lookup failed: %v", err)
	}
	if !seeders.AvailableInBuffer {
		t.Fatalf("blob should still be in the 20-day buffer")
	}
	if len(seeders.Seeders) != 2 || seeders.Seeders[0] != "NX-ALICE" || seeders.Seeders[1] != "NX-CAROL" {
		t.Fatalf("unexpected seeders: %v", seeders.Seeders)
	}
}

// Scenario #5: a member leaves before downloading -> slot removed; last pending leaver deletes R2.
func TestGroupMediaLeaveAdjustmentDeletesAtZero(t *testing.T) {
	mb := NewGroupMailbox()
	purged := make([]string, 0)
	_, err := mb.RegisterMediaWithTransfer("r2_obj_5", "GRP-5", testMediaSHA, "NX-ALICE", "tr-5",
		[]string{"NX-ALICE", "NX-BOB", "NX-CAROL", "NX-DAVE"})
	if err != nil {
		t.Fatalf("register failed: %v", err)
	}
	if _, _, err := mb.RecordMediaDownload("r2_obj_5", "NX-BOB"); err != nil {
		t.Fatalf("bob download failed: %v", err)
	}

	// Carol leaves: pending drops from 2 (Carol, Dave) to 1 (Dave).
	purged = append(purged, mb.AdjustMediaRecipients("GRP-5", []string{"NX-CAROL"})...)
	if len(purged) != 0 {
		t.Fatalf("blob must survive while Dave is still pending: %v", purged)
	}
	if got := mb.GetMedia("r2_obj_5"); got == nil || got.RemainingDownloads != 1 {
		t.Fatalf("expected 1 pending after Carol leaves, got %+v", got)
	}

	// Dave leaves too: nobody eligible is waiting -> immediate delete.
	purged = append(purged, mb.AdjustMediaRecipients("GRP-5", []string{"NX-DAVE"})...)
	if len(purged) != 1 || purged[0] != "r2_obj_5" {
		t.Fatalf("expected immediate delete of r2_obj_5, got %v", purged)
	}
	if got := mb.GetMedia("r2_obj_5"); got == nil || !got.BlobPurged || got.RemainingDownloads != 0 {
		t.Fatalf("expected purged zero-pending ref, got %+v", got)
	}

	// Bob already downloaded and is a valid seed; the leavers are no longer advertised.
	seeders, err := mb.MediaSeeders("GRP-5", "r2_obj_5", "NX-ALICE")
	if err != nil {
		t.Fatalf("seeder lookup failed: %v", err)
	}
	if len(seeders.Seeders) != 1 || seeders.Seeders[0] != "NX-BOB" {
		t.Fatalf("expected only Bob as a downloaded seed, got %v", seeders.Seeders)
	}
}

func TestGroupMediaAdjustIsIdempotentAndGroupScoped(t *testing.T) {
	mb := NewGroupMailbox()
	if _, err := mb.RegisterMediaWithTransfer("obj-a", "GRP-A", testMediaSHA, "NX-ALICE", "tr-a",
		[]string{"NX-ALICE", "NX-BOB"}); err != nil {
		t.Fatalf("register A failed: %v", err)
	}
	if _, err := mb.RegisterMediaWithTransfer("obj-b", "GRP-B", testMediaSHA, "NX-ALICE", "tr-b",
		[]string{"NX-ALICE", "NX-BOB"}); err != nil {
		t.Fatalf("register B failed: %v", err)
	}
	if purged := mb.AdjustMediaRecipients("GRP-A", []string{"NX-BOB"}); len(purged) != 1 {
		t.Fatalf("expected GRP-A purge, got %v", purged)
	}
	if got := mb.GetMedia("obj-b"); got == nil || got.RemainingDownloads != 1 {
		t.Fatalf("GRP-B media must be untouched, got %+v", got)
	}
	// Replaying the same leave event must be harmless.
	if purged := mb.AdjustMediaRecipients("GRP-A", []string{"NX-BOB"}); len(purged) != 0 {
		t.Fatalf("duplicate leave adjustment must not purge twice: %v", purged)
	}
}

func TestGroupSeedersEndpointScopesToActiveMembers(t *testing.T) {
	store, err := identity.NewStore(t.TempDir() + "/ident.json")
	if err != nil {
		t.Fatalf("identity store error: %v", err)
	}
	tokAlice := createUserSession(t, store, "NX-ALICE-S", "Alice")
	tokBob := createUserSession(t, store, "NX-BOB-S", "Bob")
	tokCarol := createUserSession(t, store, "NX-CAROL-S", "Carol")
	tokDave := createUserSession(t, store, "NX-DAVE-S", "Dave")

	repo := NewMemoryRepository(store)
	handler := NewHandler(repo, store, &spyHub{})
	purgedObjects := make([]string, 0)
	handler.SetMediaPurger(func(objectID string) { purgedObjects = append(purgedObjects, objectID) })
	mux := http.NewServeMux()
	handler.RegisterRoutes(mux)
	createTestGroup(t, mux, tokAlice, "GRP-SEED-1", "NX-BOB-S", "NX-CAROL-S")

	register := postJSON(t, mux, tokAlice, "/api/v1/groups/media/register", GroupMediaRegisterRequest{
		GroupID:    "GRP-SEED-1",
		ObjectID:   "r2_seed_obj",
		SHA256:     testMediaSHA,
		TransferID: "tr-seed-1",
	})
	if register.Code != http.StatusOK {
		t.Fatalf("register failed: %d (%s)", register.Code, register.Body.String())
	}
	var ref GroupMediaRefResponse
	_ = json.Unmarshal(register.Body.Bytes(), &ref)
	if ref.RemainingDownloads != 2 || ref.TransferID != "tr-seed-1" {
		t.Fatalf("unexpected register response: %+v", ref)
	}

	// Bob downloads: one slot left, blob still alive.
	bobAck := postJSON(t, mux, tokBob, "/api/v1/groups/media/downloaded", GroupMediaDownloadRequest{
		GroupID: "GRP-SEED-1", ObjectID: "r2_seed_obj",
	})
	if bobAck.Code != http.StatusOK {
		t.Fatalf("bob ack failed: %d (%s)", bobAck.Code, bobAck.Body.String())
	}

	// Carol asks by transfer id (she lost her in-memory offer after an app restart).
	seedResp := postJSON(t, mux, tokCarol, "/api/v1/groups/media/seeders", GroupMediaSeedersRequest{
		GroupID: "GRP-SEED-1", TransferID: "tr-seed-1",
	})
	if seedResp.Code != http.StatusOK {
		t.Fatalf("seeders failed: %d (%s)", seedResp.Code, seedResp.Body.String())
	}
	var seeders GroupMediaSeedersResponse
	_ = json.Unmarshal(seedResp.Body.Bytes(), &seeders)
	if len(seeders.Seeders) != 2 || seeders.Seeders[0] != "NX-ALICE-S" || seeders.Seeders[1] != "NX-BOB-S" {
		t.Fatalf("unexpected seeders for Carol: %+v", seeders)
	}
	if !seeders.AvailableInBuffer {
		t.Fatalf("blob should still be available for the last pending member")
	}

	// A non-member can never enumerate group vault holders.
	nonMember := postJSON(t, mux, tokDave, "/api/v1/groups/media/seeders", GroupMediaSeedersRequest{
		GroupID: "GRP-SEED-1", TransferID: "tr-seed-1",
	})
	if nonMember.Code != http.StatusForbidden {
		t.Fatalf("expected 403 for non-member seeder lookup, got %d", nonMember.Code)
	}

	// Carol is the last eligible recipient: her ACK deletes the blob immediately.
	carolAck := postJSON(t, mux, tokCarol, "/api/v1/groups/media/downloaded", GroupMediaDownloadRequest{
		GroupID: "GRP-SEED-1", ObjectID: "r2_seed_obj",
	})
	if carolAck.Code != http.StatusOK {
		t.Fatalf("carol ack failed: %d (%s)", carolAck.Code, carolAck.Body.String())
	}
	var done GroupMediaDownloadResponse
	_ = json.Unmarshal(carolAck.Body.Bytes(), &done)
	if !done.DeleteNow || done.RemainingDownloads != 0 {
		t.Fatalf("expected delete_now on last download, got %+v", done)
	}
	if len(purgedObjects) != 1 || purgedObjects[0] != "r2_seed_obj" {
		t.Fatalf("expected R2 purge after last download, got %v", purgedObjects)
	}

	// The blob is gone but Bob/Carol can still seed a re-download over P2P.
	after := postJSON(t, mux, tokBob, "/api/v1/groups/media/seeders", GroupMediaSeedersRequest{
		GroupID: "GRP-SEED-1", ObjectID: "r2_seed_obj",
	})
	var afterSeeders GroupMediaSeedersResponse
	_ = json.Unmarshal(after.Body.Bytes(), &afterSeeders)
	if afterSeeders.AvailableInBuffer {
		t.Fatalf("purged blob must report available_in_buffer=false")
	}
	if len(afterSeeders.Seeders) != 2 || afterSeeders.Seeders[0] != "NX-ALICE-S" || afterSeeders.Seeders[1] != "NX-CAROL-S" {
		t.Fatalf("unexpected seeders after purge: %+v", afterSeeders)
	}
}
