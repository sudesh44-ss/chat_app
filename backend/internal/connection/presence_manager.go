package connection

import (
	"context"
	"strconv"
	"sync"
	"time"

	"github.com/redis/go-redis/v9"
	"nexa/wire/internal/wire"
)

const (
	DefaultPresenceTTL = 45 * time.Second
	OfflinePresenceTTL = 10 * time.Second
)

const (
	LastSeenAllConnections = "ALL_CONNECTIONS"
	LastSeenSavedContacts  = "SAVED_CONTACTS"
	LastSeenNobody         = "NOBODY"

	OnlineAllConnections   = "ALL_CONNECTIONS"
	OnlineSameAsLastSeen   = "SAME_AS_LAST_SEEN"
)

type PresencePrivacyPolicy struct {
	LastSeenMode  string   `json:"last_seen_mode"`
	OnlineMode    string   `json:"online_mode"`
	ExcludedNxIDs []string `json:"excluded_nx_ids,omitempty"`
}

// PresenceManager manages user active status in Redis/RAM with 45s TTL and privacy reciprocity.
type PresenceManager struct {
	mu               sync.RWMutex
	localStatus      map[string]wire.PresenceStatus
	localOfflineMode map[string]int32
	localExpiry      map[string]time.Time
	localLastSeen    map[string]int64
	privacyPolicies  map[string]PresencePrivacyPolicy
	typingEnabled    map[string]bool
	redisClient      *redis.Client
}

func NewPresenceManager(redisClient *redis.Client) *PresenceManager {
	return &PresenceManager{
		localStatus:      make(map[string]wire.PresenceStatus),
		localOfflineMode: make(map[string]int32),
		localExpiry:      make(map[string]time.Time),
		localLastSeen:    make(map[string]int64),
		privacyPolicies:  make(map[string]PresencePrivacyPolicy),
		typingEnabled:    make(map[string]bool),
		redisClient:      redisClient,
	}
}

// SetPresence records presence status for an NX-ID with TTL.
func (pm *PresenceManager) SetPresence(ctx context.Context, nxId string, status wire.PresenceStatus, ttl time.Duration) error {
	return pm.SetPresenceWithOfflineMode(ctx, nxId, status, 0, ttl)
}

// SetPresenceWithOfflineMode records presence status and offline mode metadata for an NX-ID with TTL.
func (pm *PresenceManager) SetPresenceWithOfflineMode(ctx context.Context, nxId string, status wire.PresenceStatus, offlineMode int32, ttl time.Duration) error {
	nowMs := time.Now().UnixMilli()
	pm.mu.Lock()
	pm.localStatus[nxId] = status
	pm.localOfflineMode[nxId] = offlineMode
	pm.localExpiry[nxId] = time.Now().Add(ttl)
	pm.localLastSeen[nxId] = nowMs
	pm.mu.Unlock()

	if pm.redisClient != nil {
		key := "presence:" + nxId
		_ = pm.redisClient.Set(ctx, key, int(status), ttl).Err()
		_ = pm.redisClient.Set(ctx, "last_seen:"+nxId, nowMs, 30*24*time.Hour).Err()
		keyMode := "presence_mode:" + nxId
		return pm.redisClient.Set(ctx, keyMode, int(offlineMode), ttl).Err()
	}
	return nil
}

func (pm *PresenceManager) GetLastSeenMs(ctx context.Context, nxId string) int64 {
	if pm.redisClient != nil {
		if val, err := pm.redisClient.Get(ctx, "last_seen:"+nxId).Result(); err == nil {
			if ms, perr := strconv.ParseInt(val, 10, 64); perr == nil && ms > 0 {
				return ms
			}
		}
	}
	pm.mu.RLock()
	defer pm.mu.RUnlock()
	return pm.localLastSeen[nxId]
}

func (pm *PresenceManager) SetPrivacyPolicy(nxId string, policy PresencePrivacyPolicy) {
	if nxId == "" {
		return
	}
	if policy.LastSeenMode == "" {
		policy.LastSeenMode = LastSeenAllConnections
	}
	if policy.OnlineMode == "" {
		policy.OnlineMode = OnlineAllConnections
	}
	pm.mu.Lock()
	pm.privacyPolicies[nxId] = policy
	pm.mu.Unlock()
}

func (pm *PresenceManager) GetPrivacyPolicy(nxId string) PresencePrivacyPolicy {
	pm.mu.RLock()
	defer pm.mu.RUnlock()
	p, ok := pm.privacyPolicies[nxId]
	if !ok {
		return PresencePrivacyPolicy{
			LastSeenMode: LastSeenAllConnections,
			OnlineMode:   OnlineAllConnections,
		}
	}
	return p
}

// GetOfflineMode retrieves offline status mode for an NX-ID.
func (pm *PresenceManager) GetOfflineMode(ctx context.Context, nxId string) (int32, error) {
	if pm.redisClient != nil {
		keyMode := "presence_mode:" + nxId
		val, err := pm.redisClient.Get(ctx, keyMode).Result()
		if err == nil {
			modeInt, _ := strconv.Atoi(val)
			return int32(modeInt), nil
		}
	}

	pm.mu.RLock()
	defer pm.mu.RUnlock()
	return pm.localOfflineMode[nxId], nil
}

// GetPresence retrieves presence status for an NX-ID.
func (pm *PresenceManager) GetPresence(ctx context.Context, nxId string) (wire.PresenceStatus, error) {
	if pm.redisClient != nil {
		key := "presence:" + nxId
		val, err := pm.redisClient.Get(ctx, key).Result()
		if err == nil {
			statusInt, _ := strconv.Atoi(val)
			return wire.PresenceStatus(statusInt), nil
		}
	}

	pm.mu.RLock()
	defer pm.mu.RUnlock()

	expiry, exists := pm.localExpiry[nxId]
	if !exists || time.Now().After(expiry) {
		return wire.PresenceStatus_PRESENCE_OFFLINE, nil
	}
	return pm.localStatus[nxId], nil
}

// CanViewPeerPresence enforces the reciprocity rule:
// A user who sets their presence to HIDDEN (Active Status: OFF) cannot view others' active status.
func (pm *PresenceManager) CanViewPeerPresence(ctx context.Context, viewerNxId, peerNxId string) (bool, error) {
	allowOnline, _ := pm.CanViewWithReciprocity(ctx, viewerNxId, peerNxId, true, true)
	if !allowOnline {
		return false, nil
	}
	peerStatus, err := pm.GetPresence(ctx, peerNxId)
	if err != nil {
		return false, err
	}
	return peerStatus == wire.PresenceStatus_PRESENCE_ONLINE, nil
}

// CanViewWithReciprocity evaluates bidirectional WhatsApp/Signal reciprocity for both Online & Last Seen.
func (pm *PresenceManager) CanViewWithReciprocity(
	ctx context.Context,
	viewerNxId, peerNxId string,
	viewerInPeerContacts, peerInViewerContacts bool,
) (allowOnline bool, allowLastSeen bool) {
	if pm == nil || viewerNxId == "" || peerNxId == "" {
		return false, false
	}
	viewerStatus, _ := pm.GetPresence(ctx, viewerNxId)
	peerStatus, _ := pm.GetPresence(ctx, peerNxId)
	if viewerStatus == wire.PresenceStatus_PRESENCE_HIDDEN || peerStatus == wire.PresenceStatus_PRESENCE_HIDDEN {
		return false, false
	}

	vp := pm.GetPrivacyPolicy(viewerNxId)
	pp := pm.GetPrivacyPolicy(peerNxId)

	for _, ex := range vp.ExcludedNxIDs {
		if ex == peerNxId {
			return false, false
		}
	}
	for _, ex := range pp.ExcludedNxIDs {
		if ex == viewerNxId {
			return false, false
		}
	}

	viewerSharesLastSeen := sharesLastSeen(vp, peerInViewerContacts)
	peerSharesLastSeen := sharesLastSeen(pp, viewerInPeerContacts)
	allowLastSeen = viewerSharesLastSeen && peerSharesLastSeen

	viewerSharesOnline := sharesOnline(vp, viewerSharesLastSeen)
	peerSharesOnline := sharesOnline(pp, peerSharesLastSeen)
	allowOnline = viewerSharesOnline && peerSharesOnline
	return allowOnline, allowLastSeen
}

func sharesLastSeen(p PresencePrivacyPolicy, targetIsContact bool) bool {
	switch p.LastSeenMode {
	case LastSeenNobody:
		return false
	case LastSeenSavedContacts:
		return targetIsContact
	default:
		return true
	}
}

func sharesOnline(p PresencePrivacyPolicy, sharesLastSeen bool) bool {
	if p.OnlineMode == OnlineSameAsLastSeen {
		return sharesLastSeen
	}
	return true
}

// SetTypingIndicatorsEnabled persists the user's typing/recording privacy preference (defaults to true).
func (pm *PresenceManager) SetTypingIndicatorsEnabled(nxId string, enabled bool) {
	if pm == nil || nxId == "" {
		return
	}
	pm.mu.Lock()
	pm.typingEnabled[nxId] = enabled
	pm.mu.Unlock()
}

// IsTypingIndicatorsEnabled returns true by default unless the user explicitly disabled typing indicators.
func (pm *PresenceManager) IsTypingIndicatorsEnabled(nxId string) bool {
	if pm == nil || nxId == "" {
		return true
	}
	pm.mu.RLock()
	enabled, ok := pm.typingEnabled[nxId]
	pm.mu.RUnlock()
	if !ok {
		return true
	}
	return enabled
}

// CanExchangeTyping enforces bidirectional reciprocity: both sender and receiver must have typing indicators enabled.
func (pm *PresenceManager) CanExchangeTyping(ctx context.Context, senderNxId, receiverNxId string) bool {
	if pm == nil {
		return true
	}
	if senderNxId == "" || receiverNxId == "" {
		return false
	}
	return pm.IsTypingIndicatorsEnabled(senderNxId) && pm.IsTypingIndicatorsEnabled(receiverNxId)
}
