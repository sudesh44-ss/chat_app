package groups

import (
	"context"
	"strings"
	"sync"
	"time"
)

// GovernanceState is the durable slice of group governance. It lives on the group row so a backend
// restart can neither reset role epochs (which would let a stale offline admin command win) nor lose
// a rotated invite token or the "approve new members" gate.
type GovernanceState struct {
	RoleEpoch         int64
	ApproveNewMembers bool
	InviteToken       string
	SlowModeSeconds   int64
}

// GovernancePersistence is implemented by repositories that can store GovernanceState. It is
// optional so lightweight test repositories keep satisfying GroupRepository unchanged.
type GovernancePersistence interface {
	LoadGovernance(ctx context.Context, groupID string) (GovernanceState, error)
	SaveGovernance(ctx context.Context, groupID string, state GovernanceState) error
}

// GovernanceStore keeps the runtime-only governance state that must survive across requests but does
// not need a row per event: role epochs, rotated invite tokens, the approval queue and per-member
// read/delivery watermarks (#12, #13, #27).
//
// Like the media mailbox it is deliberately in-memory: losing it on restart only resets queues and
// watermarks, never message content or keys.
type GovernanceStore struct {
	mu                  sync.RWMutex
	epochs              map[string]int64
	invites             map[string]string
	approvals           map[string]bool
	slowModes           map[string]int64
	pending             map[string]map[string]bool
	watermarks          map[string]map[string]ReceiptWatermark
	hydrated            map[string]bool
	topicsEnabled       map[string]bool
	hideServiceMessages map[string]bool
	rulesText           map[string]string
	topics              map[string][]ForumTopic
	customTitles        map[string]map[string]string
	remainAnonymous     map[string]map[string]bool
	restrictions        map[string]map[string]MemberRestriction
	pendingInvites      map[string]map[string]PendingGroupInvite // targetNxId -> groupId -> invite
}

// ReceiptWatermark is the highest sequence a member has received / read.
type ReceiptWatermark struct {
	DeliveredSeq int64
	ReadSeq      int64
}

func NewGovernanceStore() *GovernanceStore {
	return &GovernanceStore{
		epochs:              make(map[string]int64),
		invites:             make(map[string]string),
		approvals:           make(map[string]bool),
		slowModes:           make(map[string]int64),
		pending:             make(map[string]map[string]bool),
		watermarks:          make(map[string]map[string]ReceiptWatermark),
		hydrated:            make(map[string]bool),
		topicsEnabled:       make(map[string]bool),
		hideServiceMessages: make(map[string]bool),
		rulesText:           make(map[string]string),
		topics:              make(map[string][]ForumTopic),
		customTitles:        make(map[string]map[string]string),
		remainAnonymous:     make(map[string]map[string]bool),
		restrictions:        make(map[string]map[string]MemberRestriction),
		pendingInvites:      make(map[string]map[string]PendingGroupInvite),
	}
}

// IsHydrated reports whether the durable state for a group has already been loaded this process.
func (g *GovernanceStore) IsHydrated(groupID string) bool {
	g.mu.RLock()
	defer g.mu.RUnlock()
	return g.hydrated[groupID]
}

// MarkHydrated records that a load was attempted, so a missing/failed read is not retried on every
// request.
func (g *GovernanceStore) MarkHydrated(groupID string) {
	g.mu.Lock()
	defer g.mu.Unlock()
	g.hydrated[groupID] = true
}

// Hydrate merges the persisted state into the in-memory view without ever moving an epoch backwards.
func (g *GovernanceStore) Hydrate(groupID string, state GovernanceState) {
	if groupID == "" {
		return
	}
	g.mu.Lock()
	defer g.mu.Unlock()
	if state.RoleEpoch > g.epochs[groupID] {
		g.epochs[groupID] = state.RoleEpoch
	}
	if token := strings.TrimSpace(state.InviteToken); token != "" {
		g.invites[groupID] = token
	}
	g.approvals[groupID] = state.ApproveNewMembers
	g.slowModes[groupID] = state.SlowModeSeconds
}

// Snapshot returns the durable slice for persistence.
func (g *GovernanceStore) Snapshot(groupID string) GovernanceState {
	g.mu.RLock()
	defer g.mu.RUnlock()
	return GovernanceState{
		RoleEpoch:         g.epochs[groupID],
		ApproveNewMembers: g.approvals[groupID],
		InviteToken:       g.invites[groupID],
		SlowModeSeconds:   g.slowModes[groupID],
	}
}

// Epoch returns the current role epoch for a group (0 for a fresh group).
func (g *GovernanceStore) Epoch(groupID string) int64 {
	g.mu.RLock()
	defer g.mu.RUnlock()
	return g.epochs[groupID]
}

// BumpEpoch advances and returns the new monotonic epoch.
func (g *GovernanceStore) BumpEpoch(groupID string) int64 {
	g.mu.Lock()
	defer g.mu.Unlock()
	next := NextRoleEpoch(g.epochs[groupID])
	g.epochs[groupID] = next
	return next
}

// RequireEpoch reports whether a client-supplied epoch may be applied.
// An omitted epoch (0) is accepted for backward compatibility; anything older than the current value
// is a stale offline admin action and must be rejected.
func (g *GovernanceStore) RequireEpoch(groupID string, incoming int64) bool {
	if incoming <= 0 {
		return true
	}
	g.mu.RLock()
	defer g.mu.RUnlock()
	return ShouldApplyRoleEpoch(incoming, g.epochs[groupID])
}

func (g *GovernanceStore) SetInvite(groupID, token string) {
	g.mu.Lock()
	defer g.mu.Unlock()
	g.invites[groupID] = token
}

func (g *GovernanceStore) InviteToken(groupID string) string {
	g.mu.RLock()
	defer g.mu.RUnlock()
	return g.invites[groupID]
}

// InviteAccepts compares a presented token against the rotated one.
func (g *GovernanceStore) InviteAccepts(groupID, presented string) bool {
	current := g.InviteToken(groupID)
	if current == "" {
		return false
	}
	return InviteTokenValid(current, presented)
}

func (g *GovernanceStore) SetRequiresApproval(groupID string, required bool) {
	g.mu.Lock()
	defer g.mu.Unlock()
	g.approvals[groupID] = required
}

func (g *GovernanceStore) RequiresApproval(groupID string) bool {
	g.mu.RLock()
	defer g.mu.RUnlock()
	return g.approvals[groupID]
}

// SetSlowMode stores the group's posting throttle (0 disables it).
func (g *GovernanceStore) SetSlowMode(groupID string, seconds int64) {
	g.mu.Lock()
	defer g.mu.Unlock()
	g.slowModes[groupID] = seconds
}

// SlowMode returns the posting throttle in seconds (0 when off).
func (g *GovernanceStore) SlowMode(groupID string) int64 {
	g.mu.RLock()
	defer g.mu.RUnlock()
	return g.slowModes[groupID]
}

func (g *GovernanceStore) AddPending(groupID, nxID string) {
	if nxID == "" {
		return
	}
	g.mu.Lock()
	defer g.mu.Unlock()
	if g.pending[groupID] == nil {
		g.pending[groupID] = make(map[string]bool)
	}
	g.pending[groupID][nxID] = true
}

func (g *GovernanceStore) PendingJoins(groupID string) []string {
	g.mu.RLock()
	defer g.mu.RUnlock()
	out := make([]string, 0, len(g.pending[groupID]))
	for id := range g.pending[groupID] {
		out = append(out, id)
	}
	return out
}

func (g *GovernanceStore) RemovePending(groupID, nxID string) {
	g.mu.Lock()
	defer g.mu.Unlock()
	delete(g.pending[groupID], nxID)
}

// MarkDelivered moves a member's delivery watermark forward (never backwards).
func (g *GovernanceStore) MarkDelivered(groupID, nxID string, seq int64) {
	g.mu.Lock()
	defer g.mu.Unlock()
	mark := g.watermarkLocked(groupID, nxID)
	if seq > mark.DeliveredSeq {
		mark.DeliveredSeq = seq
	}
	g.watermarks[groupID][nxID] = mark
}

// MarkRead moves a member's read watermark forward and implies delivery.
func (g *GovernanceStore) MarkRead(groupID, nxID string, seq int64) {
	g.mu.Lock()
	defer g.mu.Unlock()
	mark := g.watermarkLocked(groupID, nxID)
	if seq > mark.DeliveredSeq {
		mark.DeliveredSeq = seq
	}
	if seq > mark.ReadSeq {
		mark.ReadSeq = seq
	}
	g.watermarks[groupID][nxID] = mark
}

func (g *GovernanceStore) watermarkLocked(groupID, nxID string) ReceiptWatermark {
	if g.watermarks[groupID] == nil {
		g.watermarks[groupID] = make(map[string]ReceiptWatermark)
	}
	return g.watermarks[groupID][nxID]
}

// ReceiptCounts computes "Delivered to X/N · Read by Y/N" in O(1) storage: one integer per member.
func (g *GovernanceStore) ReceiptCounts(groupID string, seq int64) (delivered, read int) {
	g.mu.RLock()
	defer g.mu.RUnlock()
	for _, mark := range g.watermarks[groupID] {
		if mark.DeliveredSeq >= seq && seq > 0 {
			delivered++
		}
		if mark.ReadSeq >= seq && seq > 0 {
			read++
		}
	}
	return delivered, read
}

// ForgetMember implements #22: zero-trace scrub of governance state for a deleted/kicked account.
func (g *GovernanceStore) ForgetMember(groupID, nxID string) {
	g.mu.Lock()
	defer g.mu.Unlock()
	delete(g.pending[groupID], nxID)
	delete(g.watermarks[groupID], nxID)
	delete(g.customTitles[groupID], nxID)
	delete(g.remainAnonymous[groupID], nxID)
	delete(g.restrictions[groupID], nxID)
}

func (g *GovernanceStore) SetPowerSettings(groupID string, topicsEnabled *bool, hideService *bool, rulesText *string) {
	g.mu.Lock()
	defer g.mu.Unlock()
	if topicsEnabled != nil {
		g.topicsEnabled[groupID] = *topicsEnabled
		if *topicsEnabled && len(g.topics[groupID]) == 0 {
			g.topics[groupID] = []ForumTopic{
				{TopicID: "topic_general", Title: "General", IconEmoji: "#", CreatedAt: time.Now().UnixMilli()},
				{TopicID: "topic_announcements", Title: "Announcements", IconEmoji: "📣", CreatedAt: time.Now().UnixMilli()},
			}
		}
	}
	if hideService != nil {
		g.hideServiceMessages[groupID] = *hideService
	}
	if rulesText != nil {
		g.rulesText[groupID] = strings.TrimSpace(*rulesText)
	}
}

func (g *GovernanceStore) PowerSettings(groupID string) (topicsEnabled bool, hideService bool, rules string) {
	g.mu.RLock()
	defer g.mu.RUnlock()
	return g.topicsEnabled[groupID], g.hideServiceMessages[groupID], g.rulesText[groupID]
}

func (g *GovernanceStore) AddTopic(groupID string, topic ForumTopic) []ForumTopic {
	g.mu.Lock()
	defer g.mu.Unlock()
	existing := g.topics[groupID]
	for _, t := range existing {
		if t.TopicID == topic.TopicID {
			return append([]ForumTopic(nil), existing...)
		}
	}
	g.topicsEnabled[groupID] = true
	g.topics[groupID] = append(existing, topic)
	return append([]ForumTopic(nil), g.topics[groupID]...)
}

func (g *GovernanceStore) Topics(groupID string) []ForumTopic {
	g.mu.RLock()
	defer g.mu.RUnlock()
	return append([]ForumTopic(nil), g.topics[groupID]...)
}

func (g *GovernanceStore) SetCustomTitle(groupID, nxID, title string) {
	g.mu.Lock()
	defer g.mu.Unlock()
	if g.customTitles[groupID] == nil {
		g.customTitles[groupID] = make(map[string]string)
	}
	clean := strings.TrimSpace(title)
	if clean == "" {
		delete(g.customTitles[groupID], nxID)
	} else {
		g.customTitles[groupID][nxID] = clean
	}
}

func (g *GovernanceStore) CustomTitle(groupID, nxID string) string {
	g.mu.RLock()
	defer g.mu.RUnlock()
	return g.customTitles[groupID][nxID]
}

func (g *GovernanceStore) SetRemainAnonymous(groupID, nxID string, anon bool) {
	g.mu.Lock()
	defer g.mu.Unlock()
	if g.remainAnonymous[groupID] == nil {
		g.remainAnonymous[groupID] = make(map[string]bool)
	}
	g.remainAnonymous[groupID][nxID] = anon
}

func (g *GovernanceStore) RemainAnonymous(groupID, nxID string) bool {
	g.mu.RLock()
	defer g.mu.RUnlock()
	return g.remainAnonymous[groupID][nxID]
}

func (g *GovernanceStore) RestrictMember(groupID string, r MemberRestriction) {
	g.mu.Lock()
	defer g.mu.Unlock()
	if r.CanSendText && r.CanSendMedia && r.CanSendLinks && r.CanCreatePolls {
		if g.restrictions[groupID] != nil {
			delete(g.restrictions[groupID], r.UserNxID)
		}
		return
	}
	if g.restrictions[groupID] == nil {
		g.restrictions[groupID] = make(map[string]MemberRestriction)
	}
	g.restrictions[groupID][r.UserNxID] = r
}

func (g *GovernanceStore) GetMemberRestriction(groupID, nxID string, nowMs int64) (MemberRestriction, bool) {
	g.mu.RLock()
	defer g.mu.RUnlock()
	m := g.restrictions[groupID]
	if m == nil {
		return MemberRestriction{}, false
	}
	r, ok := m[nxID]
	if !ok {
		return MemberRestriction{}, false
	}
	if r.RestrictedUntil > 0 && nowMs >= r.RestrictedUntil {
		return MemberRestriction{}, false
	}
	return r, true
}

func (g *GovernanceStore) ActiveRestrictions(groupID string, nowMs int64) []MemberRestriction {
	g.mu.RLock()
	defer g.mu.RUnlock()
	out := make([]MemberRestriction, 0)
	for _, r := range g.restrictions[groupID] {
		if r.RestrictedUntil > 0 && nowMs >= r.RestrictedUntil {
			continue
		}
		out = append(out, r)
	}
	return out
}

func (g *GovernanceStore) AddPendingInvite(targetNxID string, invite PendingGroupInvite) {
	if targetNxID == "" || invite.GroupID == "" {
		return
	}
	g.mu.Lock()
	defer g.mu.Unlock()
	if g.pendingInvites[targetNxID] == nil {
		g.pendingInvites[targetNxID] = make(map[string]PendingGroupInvite)
	}
	g.pendingInvites[targetNxID][invite.GroupID] = invite
}

func (g *GovernanceStore) PendingInvitesForUser(targetNxID string) []PendingGroupInvite {
	g.mu.RLock()
	defer g.mu.RUnlock()
	m := g.pendingInvites[targetNxID]
	out := make([]PendingGroupInvite, 0, len(m))
	for _, inv := range m {
		out = append(out, inv)
	}
	return out
}

func (g *GovernanceStore) ConsumePendingInvite(targetNxID, groupID string) (PendingGroupInvite, bool) {
	g.mu.Lock()
	defer g.mu.Unlock()
	m := g.pendingInvites[targetNxID]
	if m == nil {
		return PendingGroupInvite{}, false
	}
	inv, ok := m[groupID]
	if ok {
		delete(m, groupID)
	}
	return inv, ok
}
