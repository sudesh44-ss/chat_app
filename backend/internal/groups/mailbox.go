package groups

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"strings"
	"sync"
	"time"
	"unicode"
)

// GroupEphemeralTTL is the 20-day retention window for offline group ciphertext and the ephemeral
// R2 buffer. After it elapses the ciphertext is purged and a late media tap silently falls back to a
// peer-to-peer pull from the sender's vault or any member that already downloaded the file.
const GroupEphemeralTTL = 20 * 24 * time.Hour

// GroupMediaSeederTTL is how long the metadata-only seeder directory survives after the encrypted
// R2 blob is gone. It lets a late tap resolve a group peer that already holds a verified vault copy
// without retaining any ciphertext (still ₹0 / zero-blob storage).
const GroupMediaSeederTTL = 90 * 24 * time.Hour

// MaxHistoryStubBytes is the hard product cap for a sanitized pre-join media stub. A new member must
// receive a tiny descriptor, never a file, URL or key.
const MaxHistoryStubBytes = 4 * 1024

// Allowed coarse media categories for a pre-join history stub. These never encode a filename,
// MIME subtype, R2 object id or decryption material.
const (
	MediaCategoryImage     = "IMAGE"
	MediaCategoryVideo     = "VIDEO"
	MediaCategoryAudio     = "AUDIO"
	MediaCategoryVoiceNote = "VOICE_NOTE"
	MediaCategoryPDF       = "PDF"
	MediaCategoryDocument  = "DOCUMENT"
	MediaCategoryFile      = "FILE"
)

var (
	ErrInvalidMailboxMessage  = errors.New("invalid group mailbox message")
	ErrMailboxMessageNotFound = errors.New("group mailbox message not found")
	ErrMailboxNotRecipient    = errors.New("user is not an active recipient of this group message")
	ErrMediaRefNotFound       = errors.New("group media reference not found")
	ErrInvalidMediaRef        = errors.New("invalid group media reference")
	ErrInvalidHistoryStub     = errors.New("invalid group history stub")
)

// GroupMailboxMessage stores exactly ONE ciphertext row per group message, independent of member
// count. Delivery/read state lives in lightweight per-member cursors instead of duplicated payloads.
type GroupMailboxMessage struct {
	MessageID     string
	GroupID       string
	SenderNxID    string
	Ciphertext    []byte
	CreatedAt     time.Time
	ExpiresAt     time.Time
	ActiveMembers []string // recipients, sender excluded
	DeliveredBy   map[string]bool
	ReadBy        map[string]bool
}

// DeliveredCount and ReadCount expose aggregate ticks for `✓✓` / `Read by 14/50` without leaking WHO
// read the message (privacy-preserving aggregate receipts).
func (m *GroupMailboxMessage) DeliveredCount() int { return len(m.DeliveredBy) }

func (m *GroupMailboxMessage) ReadCount() int { return len(m.ReadBy) }

func (m *GroupMailboxMessage) FullyDelivered() bool {
	return len(m.ActiveMembers) > 0 && len(m.DeliveredBy) >= len(m.ActiveMembers)
}

func (m *GroupMailboxMessage) clone() *GroupMailboxMessage {
	cp := *m
	cp.Ciphertext = append([]byte(nil), m.Ciphertext...)
	cp.ActiveMembers = append([]string(nil), m.ActiveMembers...)
	cp.DeliveredBy = make(map[string]bool, len(m.DeliveredBy))
	for k, v := range m.DeliveredBy {
		cp.DeliveredBy[k] = v
	}
	cp.ReadBy = make(map[string]bool, len(m.ReadBy))
	for k, v := range m.ReadBy {
		cp.ReadBy[k] = v
	}
	return &cp
}

// GroupMediaRef is the reference-counted metadata record for a single R2 object. The blob itself is
// uploaded once; this record only tracks how many active members still owe a download.
type GroupMediaRef struct {
	ObjectID           string
	GroupID            string
	SHA256             string
	SenderNxID         string
	TransferID         string
	CreatedAt          time.Time
	ExpiresAt          time.Time
	RemainingDownloads int
	TotalRecipients    int
	Recipients         map[string]bool
	DownloadedBy       map[string]bool
	// BlobPurged marks that the encrypted R2 object is already gone (all eligible members
	// downloaded, or the 20-day TTL elapsed). The metadata row survives inside the seeder
	// retention window so late taps can still discover vault holders for a P2P pull.
	BlobPurged bool
}

// GroupMediaSeedRecord is the metadata-only tombstone kept after the R2 blob is deleted. It never
// contains a URL, CEK or ciphertext; it exists solely so a post-20-day download can locate a group
// peer that already holds the verified vault copy.
type GroupMediaSeedRecord struct {
	ObjectID     string
	GroupID      string
	SHA256       string
	SenderNxID   string
	TransferID   string
	CreatedAt    time.Time
	ExpiresAt    time.Time
	DownloadedBy map[string]bool
}

// GroupMediaSeeders is the lookup result consumed by the Android swarm puller.
type GroupMediaSeeders struct {
	ObjectID          string
	GroupID           string
	SHA256            string
	SenderNxID        string
	TransferID        string
	ExpiresAt         time.Time
	AvailableInBuffer bool
	Seeders           []string
}

func (r *GroupMediaRef) clone() *GroupMediaRef {
	cp := *r
	cp.Recipients = make(map[string]bool, len(r.Recipients))
	for k, v := range r.Recipients {
		cp.Recipients[k] = v
	}
	cp.DownloadedBy = make(map[string]bool, len(r.DownloadedBy))
	for k, v := range r.DownloadedBy {
		cp.DownloadedBy[k] = v
	}
	return &cp
}

// GroupHistoryStub is the sanitized, key-stripped descriptor delivered to a member for media that
// was shared *before* they joined. It deliberately has no object id, SHA-256, URL or CEK field, so
// it can never trigger a download or a silent P2P pull.
type GroupHistoryStub struct {
	StubID            string `json:"stub_id"`
	GroupID           string `json:"group_id"`
	MediaCategory     string `json:"media_category"`
	SenderDisplayName string `json:"sender_display_name"`
	SentAt            int64  `json:"sent_at"`
}

// JSONSize reports the encoded size so the `<= 4 KB` contract is testable.
func (s GroupHistoryStub) JSONSize() int {
	data, err := json.Marshal(s)
	if err != nil {
		return -1
	}
	return len(data)
}

// GroupMailboxStats proves the single-copy property at a glance.
type GroupMailboxStats struct {
	CiphertextRows int
	MediaRows      int
	HistoryStubs   int
}


// FindMediaBySHA returns an existing live ref for the same group and ciphertext hash. Scenario 19:
// re-forwarding the same 90 MB video inside one group reuses the staged R2 object instead of
// registering a duplicate reference count (and the client can skip the second upload).
func (m *GroupMailbox) FindMediaBySHA(groupID, sha256Hex string) *GroupMediaRef {
	groupID = strings.TrimSpace(groupID)
	sha256Hex = strings.TrimSpace(sha256Hex)
	if groupID == "" || sha256Hex == "" {
		return nil
	}
	m.mu.RLock()
	defer m.mu.RUnlock()
	for _, ref := range m.media {
		if ref.GroupID != groupID {
			continue
		}
		if !strings.EqualFold(ref.SHA256, sha256Hex) {
			continue
		}
		if ref.BlobPurged || !m.now().Before(ref.ExpiresAt) {
			continue
		}
		return ref.clone()
	}
	return nil
}

// GroupMailbox is a thread-safe, in-memory model of the production Redis/Postgres group mailbox.
// The storage shape (one ciphertext + cursors) is what keeps 5M+ users affordable: 500 offline
// members of one group cost one row, not 500 copies.
type GroupMailbox struct {
	mu       sync.RWMutex
	ttl      time.Duration
	now      func() time.Time
	messages map[string]*GroupMailboxMessage
	order    map[string][]string // groupID -> ordered messageIDs
	media     map[string]*GroupMediaRef
	seedIndex map[string]*GroupMediaSeedRecord // post-TTL metadata-only P2P seeder tombstones
	// transferIndex maps the shared E2EE transfer id to its R2 object so a recipient that lost its
	// in-memory offer (app restart) can still resolve peers by transfer id.
	transferIndex map[string]string
	history       map[string][]GroupHistoryStub // groupID -> sanitized pre-join media descriptors
}

func NewGroupMailbox() *GroupMailbox {
	return NewGroupMailboxWithTTL(GroupEphemeralTTL)
}

func NewGroupMailboxWithTTL(ttl time.Duration) *GroupMailbox {
	if ttl <= 0 {
		ttl = GroupEphemeralTTL
	}
	return &GroupMailbox{
		ttl:           ttl,
		now:           time.Now,
		messages:      make(map[string]*GroupMailboxMessage),
		order:         make(map[string][]string),
		media:         make(map[string]*GroupMediaRef),
		seedIndex:     make(map[string]*GroupMediaSeedRecord),
		transferIndex: make(map[string]string),
		history:       make(map[string][]GroupHistoryStub),
	}
}

// Enqueue stores one ciphertext row and the per-member cursors for a group message.
func (m *GroupMailbox) Enqueue(
	messageID, groupID, senderNxID string,
	ciphertext []byte,
	activeMemberNxIDs []string,
) (*GroupMailboxMessage, error) {
	messageID = strings.TrimSpace(messageID)
	groupID = strings.TrimSpace(groupID)
	senderNxID = strings.TrimSpace(senderNxID)
	if messageID == "" || groupID == "" || len(ciphertext) == 0 {
		return nil, ErrInvalidMailboxMessage
	}

	now := m.now()
	recipients := make([]string, 0, len(activeMemberNxIDs))
	seen := make(map[string]bool, len(activeMemberNxIDs))
	for _, member := range activeMemberNxIDs {
		member = strings.TrimSpace(member)
		if member == "" || member == senderNxID || seen[member] {
			continue
		}
		seen[member] = true
		recipients = append(recipients, member)
	}

	msg := &GroupMailboxMessage{
		MessageID:     messageID,
		GroupID:       groupID,
		SenderNxID:    senderNxID,
		Ciphertext:    append([]byte(nil), ciphertext...),
		CreatedAt:     now,
		ExpiresAt:     now.Add(m.ttl),
		ActiveMembers: recipients,
		DeliveredBy:   make(map[string]bool, len(recipients)),
		ReadBy:        make(map[string]bool, len(recipients)),
	}

	m.mu.Lock()
	defer m.mu.Unlock()
	if existing, ok := m.messages[messageID]; ok {
		return existing.clone(), nil // idempotent enqueue
	}
	m.messages[messageID] = msg
	m.order[groupID] = append(m.order[groupID], messageID)
	return msg.clone(), nil
}

// AckDelivery marks one member's delivery cursor. When every recipient has ACKed, the single
// ciphertext row is deleted immediately (all members already hold it locally).
func (m *GroupMailbox) AckDelivery(messageID, memberNxID string) (fullyDelivered bool, err error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	msg, ok := m.messages[messageID]
	if !ok {
		return false, ErrMailboxMessageNotFound
	}
	if !contains(msg.ActiveMembers, memberNxID) {
		return false, ErrMailboxNotRecipient
	}
	msg.DeliveredBy[memberNxID] = true
	if msg.FullyDelivered() {
		m.removeLocked(messageID, msg.GroupID)
		return true, nil
	}
	return false, nil
}

// AckRead records a read receipt without deleting the row (other members may still be offline).
func (m *GroupMailbox) AckRead(messageID, memberNxID string) (readCount int, err error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	msg, ok := m.messages[messageID]
	if !ok {
		return 0, ErrMailboxMessageNotFound
	}
	if !contains(msg.ActiveMembers, memberNxID) {
		return 0, ErrMailboxNotRecipient
	}
	msg.ReadBy[memberNxID] = true
	return len(msg.ReadBy), nil
}

// PendingForMember returns the ordered ciphertext rows a member has not ACKed yet. Every member reads
// the same row - there is no per-member payload duplication.
func (m *GroupMailbox) PendingForMember(groupID, memberNxID string) []*GroupMailboxMessage {
	m.mu.RLock()
	defer m.mu.RUnlock()
	out := make([]*GroupMailboxMessage, 0)
	for _, id := range m.order[groupID] {
		msg, ok := m.messages[id]
		if !ok {
			continue
		}
		if !contains(msg.ActiveMembers, memberNxID) {
			continue
		}
		if msg.DeliveredBy[memberNxID] {
			continue
		}
		out = append(out, msg.clone())
	}
	return out
}

func (m *GroupMailbox) GetMessage(messageID string) *GroupMailboxMessage {
	m.mu.RLock()
	defer m.mu.RUnlock()
	msg, ok := m.messages[messageID]
	if !ok {
		return nil
	}
	return msg.clone()
}

// PurgeExpired drops ciphertext rows whose 20-day TTL has elapsed.
func (m *GroupMailbox) PurgeExpired() int {
	m.mu.Lock()
	defer m.mu.Unlock()
	now := m.now()
	purged := 0
	for id, msg := range m.messages {
		if !now.Before(msg.ExpiresAt) {
			m.removeLocked(id, msg.GroupID)
			purged++
		}
	}
	return purged
}

// RegisterMedia creates the reference-counted R2 record. The sender's own vault copy never consumes
// a recipient slot, so remaining downloads starts at activeMemberCount - 1.
func (m *GroupMailbox) RegisterMedia(
	objectID, groupID, sha256, senderNxID string,
	activeMemberNxIDs []string,
) (*GroupMediaRef, error) {
	return m.RegisterMediaWithTransfer(objectID, groupID, sha256, senderNxID, "", activeMemberNxIDs)
}

// RegisterMediaWithTransfer also records the shared E2EE transfer id so a recipient that lost its
// in-memory CEK/URL after a restart can resolve online vault holders through the seeder endpoint.
func (m *GroupMailbox) RegisterMediaWithTransfer(
	objectID, groupID, sha256, senderNxID, transferID string,
	activeMemberNxIDs []string,
) (*GroupMediaRef, error) {
	objectID = strings.TrimSpace(objectID)
	groupID = strings.TrimSpace(groupID)
	sha256 = strings.ToLower(strings.TrimSpace(sha256))
	senderNxID = strings.TrimSpace(senderNxID)
	transferID = strings.TrimSpace(transferID)
	if objectID == "" || groupID == "" || !isSHA256Hex(sha256) {
		return nil, ErrInvalidMediaRef
	}

	now := m.now()
	recipients := make(map[string]bool)
	for _, member := range activeMemberNxIDs {
		member = strings.TrimSpace(member)
		if member != "" && member != senderNxID {
			recipients[member] = true
		}
	}
	if len(recipients) == 0 {
		return nil, ErrInvalidMediaRef
	}

	ref := &GroupMediaRef{
		ObjectID:           objectID,
		GroupID:            groupID,
		SHA256:             sha256,
		SenderNxID:         senderNxID,
		TransferID:         transferID,
		CreatedAt:          now,
		ExpiresAt:          now.Add(m.ttl),
		RemainingDownloads: len(recipients),
		TotalRecipients:    len(recipients),
		Recipients:         recipients,
		DownloadedBy:       make(map[string]bool, len(recipients)),
	}

	m.mu.Lock()
	defer m.mu.Unlock()
	if existing, ok := m.media[objectID]; ok {
		return existing.clone(), nil
	}
	m.media[objectID] = ref
	if transferID != "" {
		m.transferIndex[transferID] = objectID
	}
	return ref.clone(), nil
}

// RecordMediaDownload decrements the reference counter idempotently and reports when the R2 object
// must be deleted (remaining == 0).
func (m *GroupMailbox) RecordMediaDownload(objectID, memberNxID string) (deleteNow bool, remaining int, err error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	ref, ok := m.media[objectID]
	if !ok {
		return false, 0, ErrMediaRefNotFound
	}
	if memberNxID == "" {
		return false, ref.RemainingDownloads, ErrMailboxNotRecipient
	}
	if len(ref.Recipients) > 0 && !ref.Recipients[memberNxID] {
		// The sender already owns the plaintext vault copy and must not consume a recipient slot.
		return false, ref.RemainingDownloads, ErrMailboxNotRecipient
	}
	if ref.DownloadedBy[memberNxID] {
		return ref.RemainingDownloads == 0, ref.RemainingDownloads, nil
	}
	ref.DownloadedBy[memberNxID] = true
	if ref.RemainingDownloads > 0 {
		ref.RemainingDownloads--
	}
	if ref.RemainingDownloads == 0 {
		return true, 0, nil
	}
	return false, ref.RemainingDownloads, nil
}

func (m *GroupMailbox) GetMedia(objectID string) *GroupMediaRef {
	m.mu.RLock()
	defer m.mu.RUnlock()
	ref, ok := m.media[objectID]
	if !ok {
		return nil
	}
	return ref.clone()
}

// MarkMediaBlobPurged flags an active ref whose encrypted R2 object has been deleted. The ref itself
// is kept (metadata only) so seeder lookups keep working until the seeder retention window ends.
func (m *GroupMailbox) MarkMediaBlobPurged(objectID string) {
	objectID = strings.TrimSpace(objectID)
	m.mu.Lock()
	defer m.mu.Unlock()
	if ref, ok := m.media[objectID]; ok {
		ref.BlobPurged = true
	}
}

// AdjustMediaRecipients removes departing/followers from every eligible-recipient snapshot in the
// group and returns the object IDs whose blob must be deleted immediately because nobody eligible is
// still waiting for it. Downloaded history is preserved for the seeder directory.
func (m *GroupMailbox) AdjustMediaRecipients(groupID string, removedNxIDs []string) []string {
	groupID = strings.TrimSpace(groupID)
	removed := make(map[string]bool, len(removedNxIDs))
	for _, id := range removedNxIDs {
		if id = strings.TrimSpace(id); id != "" {
			removed[id] = true
		}
	}
	if groupID == "" || len(removed) == 0 {
		return nil
	}

	m.mu.Lock()
	defer m.mu.Unlock()
	purge := make([]string, 0)
	for objectID, ref := range m.media {
		if ref.GroupID != groupID {
			continue
		}
		changed := false
		for member := range ref.Recipients {
			if !removed[member] {
				continue
			}
			delete(ref.Recipients, member)
			changed = true
		}
		if !changed {
			continue
		}
		// Recompute from the source of truth instead of blindly decrementing, so repeated leave/kick
		// events (or an already-downloaded leaver) can never desynchronise the counter.
		pending := 0
		for member := range ref.Recipients {
			if !ref.DownloadedBy[member] {
				pending++
			}
		}
		ref.RemainingDownloads = pending
		if pending == 0 && !ref.BlobPurged {
			ref.BlobPurged = true
			purge = append(purge, objectID)
		}
	}
	return purge
}

// MediaSeeders resolves who can serve the object right now: the original sender plus every group
// member that already downloaded and verified the SHA-256 vault copy. The requester is excluded.
// The lookup works both while the R2 buffer is alive and after it expired (metadata tombstone).
func (m *GroupMailbox) MediaSeeders(groupID, objectID, requesterNxID string) (*GroupMediaSeeders, error) {
	groupID = strings.TrimSpace(groupID)
	objectID = strings.TrimSpace(objectID)
	requesterNxID = strings.TrimSpace(requesterNxID)
	if objectID == "" {
		return nil, ErrInvalidMediaRef
	}

	m.mu.RLock()
	defer m.mu.RUnlock()

	if ref, ok := m.media[objectID]; ok {
		if ref.GroupID != groupID {
			return nil, ErrMediaRefNotFound
		}
		return &GroupMediaSeeders{
			ObjectID:          ref.ObjectID,
			GroupID:           ref.GroupID,
			SHA256:            ref.SHA256,
			SenderNxID:        ref.SenderNxID,
			TransferID:        ref.TransferID,
			ExpiresAt:         ref.ExpiresAt,
			AvailableInBuffer: !ref.BlobPurged && m.now().Before(ref.ExpiresAt),
			Seeders:           uniqueSeeders(ref.SenderNxID, ref.DownloadedBy, requesterNxID),
		}, nil
	}

	rec, ok := m.seedIndex[objectID]
	if !ok || rec.GroupID != groupID {
		return nil, ErrMediaRefNotFound
	}
	return &GroupMediaSeeders{
		ObjectID:          rec.ObjectID,
		GroupID:           rec.GroupID,
		SHA256:            rec.SHA256,
		SenderNxID:        rec.SenderNxID,
		TransferID:        rec.TransferID,
		ExpiresAt:         rec.ExpiresAt,
		AvailableInBuffer: false,
		Seeders:           uniqueSeeders(rec.SenderNxID, rec.DownloadedBy, requesterNxID),
	}, nil
}

// MediaSeedersByTransfer resolves the object from the shared E2EE transfer id. Recipients do not
// persist the R2 object key (the CEK stays in RAM), so this is the restart-safe lookup path.
func (m *GroupMailbox) MediaSeedersByTransfer(groupID, transferID, requesterNxID string) (*GroupMediaSeeders, error) {
	transferID = strings.TrimSpace(transferID)
	if transferID == "" {
		return nil, ErrInvalidMediaRef
	}
	m.mu.RLock()
	objectID, ok := m.transferIndex[transferID]
	m.mu.RUnlock()
	if !ok {
		return nil, ErrMediaRefNotFound
	}
	return m.MediaSeeders(groupID, objectID, requesterNxID)
}

func uniqueSeeders(senderNxID string, downloadedBy map[string]bool, requesterNxID string) []string {
	out := make([]string, 0, len(downloadedBy)+1)
	seen := make(map[string]bool, len(downloadedBy)+1)
	add := func(id string) {
		id = strings.TrimSpace(id)
		if id == "" || id == requesterNxID || seen[id] {
			return
		}
		seen[id] = true
		out = append(out, id)
	}
	// Sender first: if it is online it is usually the cheapest, most complete seed.
	add(senderNxID)
	for id := range downloadedBy {
		add(id)
	}
	return out
}

// PurgeExpiredMedia removes media refs whose 20-day buffer expired regardless of download count and
// returns the object IDs whose R2 blobs must be deleted. A metadata-only seeder tombstone is kept for
// members that already hold the file so post-20-day downloads can still resolve a P2P peer.
func (m *GroupMailbox) PurgeExpiredMedia() int {
	return len(m.PurgeExpiredMediaIDs())
}

// PurgeExpiredMediaIDs is the object-id-returning form used by the server to purge real R2 blobs.
func (m *GroupMailbox) PurgeExpiredMediaIDs() []string {
	m.mu.Lock()
	defer m.mu.Unlock()
	now := m.now()
	purged := make([]string, 0)
	for id, ref := range m.media {
		if now.Before(ref.ExpiresAt) {
			continue
		}
		if len(ref.DownloadedBy) > 0 {
			downloaded := make(map[string]bool, len(ref.DownloadedBy))
			for member, ok := range ref.DownloadedBy {
				downloaded[member] = ok
			}
			m.seedIndex[id] = &GroupMediaSeedRecord{
				ObjectID:     ref.ObjectID,
				GroupID:      ref.GroupID,
				SHA256:       ref.SHA256,
				SenderNxID:   ref.SenderNxID,
				TransferID:   ref.TransferID,
				CreatedAt:    ref.CreatedAt,
				ExpiresAt:    now.Add(GroupMediaSeederTTL),
				DownloadedBy: downloaded,
			}
		} else if ref.TransferID != "" {
			delete(m.transferIndex, ref.TransferID)
		}
		delete(m.media, id)
		purged = append(purged, id)
	}
	// Bound the metadata directory: no ciphertext is kept, only NX IDs of verified holders.
	for id, rec := range m.seedIndex {
		if !now.Before(rec.ExpiresAt) {
			delete(m.seedIndex, id)
			if rec.TransferID != "" {
				delete(m.transferIndex, rec.TransferID)
			}
		}
	}
	return purged
}

// RecordMediaHistoryStub stores only the non-sensitive descriptor of media shared in a group. The
// object id, SHA-256 and CEK are never copied here, so even a full history query cannot leak them.
func (m *GroupMailbox) RecordMediaHistoryStub(
	groupID, senderNxID, senderDisplayName, mediaCategory string,
	sentAt time.Time,
) (*GroupHistoryStub, error) {
	groupID = strings.TrimSpace(groupID)
	senderNxID = strings.TrimSpace(senderNxID)
	mediaCategory = strings.ToUpper(strings.TrimSpace(mediaCategory))
	if groupID == "" || !isAllowedMediaCategory(mediaCategory) || sentAt.IsZero() {
		return nil, ErrInvalidHistoryStub
	}

	stub := GroupHistoryStub{
		StubID:            historyStubID(groupID, senderNxID, sentAt, mediaCategory),
		GroupID:           groupID,
		MediaCategory:     mediaCategory,
		SenderDisplayName: sanitizeDisplayName(senderDisplayName),
		SentAt:            sentAt.UnixMilli(),
	}
	// The display name is bounded, but enforce the product cap explicitly.
	if stub.JSONSize() > MaxHistoryStubBytes {
		return nil, ErrInvalidHistoryStub
	}

	m.mu.Lock()
	defer m.mu.Unlock()
	for _, existing := range m.history[groupID] {
		if existing.StubID == stub.StubID {
			cp := existing
			return &cp, nil // idempotent
		}
	}
	m.history[groupID] = append(m.history[groupID], stub)
	cp := stub
	return &cp, nil
}

// PreJoinMediaStubs returns sanitized stubs for media shared strictly before joinedAt. Media sent at
// or after the join timestamp is excluded because that member can decrypt it normally.
func (m *GroupMailbox) PreJoinMediaStubs(groupID string, joinedAt time.Time) []GroupHistoryStub {
	groupID = strings.TrimSpace(groupID)
	if groupID == "" || joinedAt.IsZero() {
		return []GroupHistoryStub{}
	}
	m.mu.RLock()
	defer m.mu.RUnlock()
	out := make([]GroupHistoryStub, 0)
	for _, stub := range m.history[groupID] {
		if stub.SentAt >= joinedAt.UnixMilli() {
			continue
		}
		if stub.JSONSize() > MaxHistoryStubBytes {
			continue
		}
		out = append(out, stub)
	}
	return out
}

func (m *GroupMailbox) Stats() GroupMailboxStats {
	m.mu.RLock()
	defer m.mu.RUnlock()
	historyCount := 0
	for _, stubs := range m.history {
		historyCount += len(stubs)
	}
	return GroupMailboxStats{
		CiphertextRows: len(m.messages),
		MediaRows:      len(m.media),
		HistoryStubs:   historyCount,
	}
}

func (m *GroupMailbox) removeLocked(messageID, groupID string) {
	delete(m.messages, messageID)
	ids := m.order[groupID]
	for i, id := range ids {
		if id == messageID {
			m.order[groupID] = append(ids[:i], ids[i+1:]...)
			break
		}
	}
	if len(m.order[groupID]) == 0 {
		delete(m.order, groupID)
	}
}

func contains(list []string, target string) bool {
	for _, value := range list {
		if value == target {
			return true
		}
	}
	return false
}

func isAllowedMediaCategory(category string) bool {
	switch category {
	case MediaCategoryImage, MediaCategoryVideo, MediaCategoryAudio,
		MediaCategoryVoiceNote, MediaCategoryPDF, MediaCategoryDocument, MediaCategoryFile:
		return true
	default:
		return false
	}
}

// historyStubID derives a stable, non-reversible id. The object id and SHA-256 are never inputs that
// are exposed; only a truncated digest leaves this function.
func historyStubID(groupID, senderNxID string, sentAt time.Time, category string) string {
	sum := sha256.Sum256([]byte(groupID + "|" + senderNxID + "|" + sentAt.UTC().Format(time.RFC3339Nano) + "|" + category))
	return "stub_" + hex.EncodeToString(sum[:])[:20]
}

func sanitizeDisplayName(raw string) string {
	cleaned := strings.Map(func(r rune) rune {
		if unicode.IsControl(r) || (r >= '\u202A' && r <= '\u202E') || (r >= '\u2066' && r <= '\u2069') {
			return -1
		}
		return r
	}, strings.TrimSpace(raw))
	cleaned = strings.Join(strings.Fields(cleaned), " ")
	if cleaned == "" {
		return "Group member"
	}
	runes := []rune(cleaned)
	if len(runes) > 80 {
		runes = runes[:80]
	}
	return string(runes)
}

func isSHA256Hex(value string) bool {
	if len(value) != 64 {
		return false
	}
	for _, r := range value {
		if (r < '0' || r > '9') && (r < 'a' || r > 'f') {
			return false
		}
	}
	return true
}
