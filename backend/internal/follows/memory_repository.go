package follows

import (
	"context"
	"fmt"
	"sort"
	"strings"
	"sync"
	"time"

	"nexa/wire/internal/identity"
)

type MemoryRepository struct {
	mu       sync.RWMutex
	accounts identity.IdentityRepository
	rel      RelationshipChecker
	edges    map[string]*FollowEdge  // "follower:following" -> FollowEdge
	policies map[string]FollowPolicy // nxID -> FollowPolicy
}

func NewMemoryRepository(accounts identity.IdentityRepository, rel RelationshipChecker) *MemoryRepository {
	return &MemoryRepository{
		accounts: accounts,
		rel:      rel,
		edges:    make(map[string]*FollowEdge),
		policies: make(map[string]FollowPolicy),
	}
}

var _ FollowRepository = (*MemoryRepository)(nil)

func edgeKey(follower, following string) string {
	return fmt.Sprintf("%s:%s", follower, following)
}

func (m *MemoryRepository) resolveProfile(nxID string) (name, avatar string) {
	name = nxID
	if m.accounts != nil {
		if acc, ok := m.accounts.GetAccountByNxID(nxID); ok && acc != nil {
			if strings.TrimSpace(acc.ProfileName) != "" {
				name = strings.TrimSpace(acc.ProfileName)
			}
			avatar = acc.AvatarUrl
		}
	}
	return
}

func (m *MemoryRepository) checkUserExists(nxID string) error {
	if !identity.IsValidNxID(nxID) {
		return ErrInvalidNxID
	}
	if m.accounts != nil {
		acc, ok := m.accounts.GetAccountByNxID(nxID)
		if !ok || acc == nil {
			return ErrUserNotFound
		}
	}
	return nil
}

func (m *MemoryRepository) Follow(ctx context.Context, followerNxID, targetNxID string) (*FollowStats, FollowStatus, error) {
	if followerNxID == targetNxID {
		return nil, "", ErrSelfFollow
	}
	if !identity.IsValidNxID(followerNxID) {
		return nil, "", ErrInvalidNxID
	}
	if err := m.checkUserExists(targetNxID); err != nil {
		return nil, "", err
	}
	if m.rel != nil {
		blocked, err := m.rel.IsBlocked(ctx, followerNxID, targetNxID)
		if err != nil {
			return nil, "", err
		}
		if blocked {
			return nil, "", ErrBlockedByUser
		}
	}

	m.mu.Lock()
	policy := m.policies[targetNxID]
	if policy == "" {
		policy = FollowPolicyEveryone
	}
	m.mu.Unlock()

	desiredStatus := FollowStatusActive
	switch policy {
	case FollowPolicyContactsOnly:
		connected := false
		if m.rel != nil {
			var err error
			connected, err = m.rel.IsConnected(ctx, followerNxID, targetNxID)
			if err != nil {
				return nil, "", err
			}
		}
		if !connected {
			return nil, "", ErrFollowNotAllowed
		}
	case FollowPolicyRequireApproval:
		desiredStatus = FollowStatusPendingApproval
	}

	now := time.Now().UnixMilli()
	m.mu.Lock()
	key := edgeKey(followerNxID, targetNxID)
	existing := m.edges[key]
	if existing != nil && existing.Status == FollowStatusActive {
		desiredStatus = FollowStatusActive
	} else {
		createdAt := now
		if existing != nil {
			createdAt = existing.CreatedAt
		}
		m.edges[key] = &FollowEdge{
			FollowerNxID:  followerNxID,
			FollowingNxID: targetNxID,
			Status:        desiredStatus,
			CreatedAt:     createdAt,
			UpdatedAt:     now,
		}
	}
	stats := m.computeStatsLocked(followerNxID, targetNxID)
	m.mu.Unlock()

	return stats, desiredStatus, nil
}

func (m *MemoryRepository) Unfollow(ctx context.Context, followerNxID, targetNxID string) (*FollowStats, error) {
	if followerNxID == targetNxID {
		return nil, ErrSelfFollow
	}
	if !identity.IsValidNxID(followerNxID) || !identity.IsValidNxID(targetNxID) {
		return nil, ErrInvalidNxID
	}

	m.mu.Lock()
	delete(m.edges, edgeKey(followerNxID, targetNxID))
	stats := m.computeStatsLocked(followerNxID, targetNxID)
	m.mu.Unlock()

	return stats, nil
}

func (m *MemoryRepository) AcceptFollowRequest(ctx context.Context, targetNxID, followerNxID string) (*FollowStats, error) {
	if !identity.IsValidNxID(targetNxID) || !identity.IsValidNxID(followerNxID) {
		return nil, ErrInvalidNxID
	}

	now := time.Now().UnixMilli()
	m.mu.Lock()
	defer m.mu.Unlock()

	key := edgeKey(followerNxID, targetNxID)
	edge := m.edges[key]
	if edge == nil || edge.Status != FollowStatusPendingApproval {
		return nil, ErrRequestNotFound
	}
	edge.Status = FollowStatusActive
	edge.UpdatedAt = now
	return m.computeStatsLocked(targetNxID, followerNxID), nil
}

func (m *MemoryRepository) RejectFollowRequest(ctx context.Context, targetNxID, followerNxID string) error {
	if !identity.IsValidNxID(targetNxID) || !identity.IsValidNxID(followerNxID) {
		return ErrInvalidNxID
	}

	m.mu.Lock()
	defer m.mu.Unlock()

	key := edgeKey(followerNxID, targetNxID)
	edge := m.edges[key]
	if edge == nil || edge.Status != FollowStatusPendingApproval {
		return ErrRequestNotFound
	}
	delete(m.edges, key)
	return nil
}

func (m *MemoryRepository) GetFollowStats(ctx context.Context, viewerNxID, targetNxID string) (*FollowStats, error) {
	if err := m.checkUserExists(targetNxID); err != nil {
		return nil, err
	}
	if m.rel != nil && viewerNxID != "" && viewerNxID != targetNxID {
		if blocked, _ := m.rel.IsBlocked(ctx, viewerNxID, targetNxID); blocked {
			return nil, ErrUserNotFound
		}
	}

	m.mu.RLock()
	stats := m.computeStatsLocked(viewerNxID, targetNxID)
	m.mu.RUnlock()
	return stats, nil
}

func (m *MemoryRepository) computeStatsLocked(viewerNxID, targetNxID string) *FollowStats {
	followers := 0
	following := 0
	for _, edge := range m.edges {
		if edge.Status != FollowStatusActive {
			continue
		}
		if edge.FollowingNxID == targetNxID {
			followers++
		}
		if edge.FollowerNxID == targetNxID {
			following++
		}
	}

	followStatus := FollowStatusNone
	isFollowing := false
	isFollowedBy := false
	if viewerNxID != "" && viewerNxID != targetNxID {
		if e := m.edges[edgeKey(viewerNxID, targetNxID)]; e != nil {
			followStatus = e.Status
			isFollowing = e.Status == FollowStatusActive
		}
		if rev := m.edges[edgeKey(targetNxID, viewerNxID)]; rev != nil && rev.Status == FollowStatusActive {
			isFollowedBy = true
		}
	}

	policy := m.policies[targetNxID]
	if policy == "" {
		policy = FollowPolicyEveryone
	}

	return &FollowStats{
		NxID:           targetNxID,
		FollowersCount: followers,
		FollowingCount: following,
		IsFollowing:    isFollowing,
		IsFollowedBy:   isFollowedBy,
		IsMutual:       isFollowing && isFollowedBy,
		FollowStatus:   followStatus,
		TargetPolicy:   policy,
	}
}

func (m *MemoryRepository) ListFollowers(ctx context.Context, viewerNxID, targetNxID string, limit, offset int) ([]*FollowUserProfile, error) {
	if err := m.checkUserExists(targetNxID); err != nil {
		return nil, err
	}
	m.mu.RLock()
	defer m.mu.RUnlock()

	var list []*FollowUserProfile
	for _, edge := range m.edges {
		if edge.FollowingNxID == targetNxID && edge.Status == FollowStatusActive {
			list = append(list, m.buildUserProfileLocked(viewerNxID, edge.FollowerNxID, edge.Status, edge.CreatedAt))
		}
	}
	return sortAndPaginate(list, limit, offset), nil
}

func (m *MemoryRepository) ListFollowing(ctx context.Context, viewerNxID, targetNxID string, limit, offset int) ([]*FollowUserProfile, error) {
	if err := m.checkUserExists(targetNxID); err != nil {
		return nil, err
	}
	m.mu.RLock()
	defer m.mu.RUnlock()

	var list []*FollowUserProfile
	for _, edge := range m.edges {
		if edge.FollowerNxID == targetNxID && edge.Status == FollowStatusActive {
			list = append(list, m.buildUserProfileLocked(viewerNxID, edge.FollowingNxID, edge.Status, edge.CreatedAt))
		}
	}
	return sortAndPaginate(list, limit, offset), nil
}

func (m *MemoryRepository) ListIncomingFollowRequests(ctx context.Context, targetNxID string, limit, offset int) ([]*FollowUserProfile, error) {
	if !identity.IsValidNxID(targetNxID) {
		return nil, ErrInvalidNxID
	}
	m.mu.RLock()
	defer m.mu.RUnlock()

	var list []*FollowUserProfile
	for _, edge := range m.edges {
		if edge.FollowingNxID == targetNxID && edge.Status == FollowStatusPendingApproval {
			list = append(list, m.buildUserProfileLocked(targetNxID, edge.FollowerNxID, edge.Status, edge.CreatedAt))
		}
	}
	return sortAndPaginate(list, limit, offset), nil
}

func (m *MemoryRepository) buildUserProfileLocked(viewerNxID, peerNxID string, status FollowStatus, createdAt int64) *FollowUserProfile {
	name, avatar := m.resolveProfile(peerNxID)
	iFollow := false
	followsMe := false
	if viewerNxID != "" && viewerNxID != peerNxID {
		if e := m.edges[edgeKey(viewerNxID, peerNxID)]; e != nil && e.Status == FollowStatusActive {
			iFollow = true
		}
		if e := m.edges[edgeKey(peerNxID, viewerNxID)]; e != nil && e.Status == FollowStatusActive {
			followsMe = true
		}
	}
	return &FollowUserProfile{
		NxID:           peerNxID,
		DisplayName:    name,
		AvatarUrl:      avatar,
		Status:         status,
		IsFollowedByMe: iFollow,
		FollowsMe:      followsMe,
		IsMutual:       iFollow && followsMe,
		CreatedAt:      createdAt,
	}
}

func sortAndPaginate(list []*FollowUserProfile, limit, offset int) []*FollowUserProfile {
	sort.Slice(list, func(i, j int) bool {
		if list[i].CreatedAt == list[j].CreatedAt {
			return list[i].NxID < list[j].NxID
		}
		return list[i].CreatedAt > list[j].CreatedAt
	})
	if offset < 0 {
		offset = 0
	}
	if offset >= len(list) {
		return []*FollowUserProfile{}
	}
	if limit <= 0 {
		limit = 50
	}
	end := offset + limit
	if end > len(list) {
		end = len(list)
	}
	return list[offset:end]
}

func (m *MemoryRepository) GetFollowPolicy(ctx context.Context, nxID string) (FollowPolicy, error) {
	m.mu.RLock()
	p := m.policies[nxID]
	m.mu.RUnlock()
	if p == "" {
		return FollowPolicyEveryone, nil
	}
	return p, nil
}

func (m *MemoryRepository) SetFollowPolicy(ctx context.Context, nxID string, policy FollowPolicy) error {
	if _, ok := ParseFollowPolicy(string(policy)); !ok {
		return ErrInvalidPolicy
	}
	m.mu.Lock()
	m.policies[nxID] = policy
	m.mu.Unlock()
	return nil
}

func (m *MemoryRepository) IsMutualFollow(ctx context.Context, userA, userB string) (bool, error) {
	if userA == "" || userB == "" || userA == userB {
		return false, nil
	}
	m.mu.RLock()
	e1 := m.edges[edgeKey(userA, userB)]
	e2 := m.edges[edgeKey(userB, userA)]
	m.mu.RUnlock()
	return e1 != nil && e1.Status == FollowStatusActive && e2 != nil && e2.Status == FollowStatusActive, nil
}
