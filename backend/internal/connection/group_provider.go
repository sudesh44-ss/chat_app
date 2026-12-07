package connection

import (
	"context"
	"fmt"
	"sync"
	"time"

	"github.com/redis/go-redis/v9"
)

// GroupMembershipProvider defines operations for group authorization and fan-out.
type GroupMembershipProvider interface {
	GetGroupMembers(ctx context.Context, groupId string) ([]string, error)
	IsMember(ctx context.Context, groupId string, nxId string) (bool, error)
	GetMemberRole(ctx context.Context, groupId, nxId string) (string, error)
	AddMember(ctx context.Context, groupId, nxId, role string) error
	RemoveMember(ctx context.Context, groupId, nxId string) error
	GetGroupPermissions(ctx context.Context, groupId string) (string, string, error)
	SetGroupPermissions(ctx context.Context, groupId, sendPerm, replyPerm string) error
}

// GroupRestrictionChecker is optionally implemented by providers that enforce per-member text restrictions.
type GroupRestrictionChecker interface {
	CanMemberSendText(ctx context.Context, groupId, nxId string, nowMs int64) bool
}

// InMemoryGroupProvider provides a thread-safe in-memory group membership store for tests and standalone relay.
type InMemoryGroupProvider struct {
	mu           sync.RWMutex
	members      map[string]map[string]string // groupId -> nxId -> role
	permissions  map[string][2]string         // groupId -> [sendPerm, replyPerm]
	restrictions map[string]map[string]int64  // groupId -> nxId -> blockedUntilMs (-1 = permanent)
}

func NewInMemoryGroupProvider() *InMemoryGroupProvider {
	return &InMemoryGroupProvider{
		members:      make(map[string]map[string]string),
		permissions:  make(map[string][2]string),
		restrictions: make(map[string]map[string]int64),
	}
}

func (p *InMemoryGroupProvider) SetMemberTextRestriction(groupId, nxId string, allowText bool, restrictedUntilMs int64) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if allowText {
		if p.restrictions[groupId] != nil {
			delete(p.restrictions[groupId], nxId)
		}
		return
	}
	if p.restrictions[groupId] == nil {
		p.restrictions[groupId] = make(map[string]int64)
	}
	if restrictedUntilMs <= 0 {
		p.restrictions[groupId][nxId] = -1
	} else {
		p.restrictions[groupId][nxId] = restrictedUntilMs
	}
}

func (p *InMemoryGroupProvider) CanMemberSendText(ctx context.Context, groupId, nxId string, nowMs int64) bool {
	p.mu.RLock()
	defer p.mu.RUnlock()
	if groupMap, exists := p.members[groupId]; exists && groupMap[nxId] == "ADMIN" {
		return true
	}
	rmap := p.restrictions[groupId]
	if rmap == nil {
		return true
	}
	until, found := rmap[nxId]
	if !found {
		return true
	}
	if until > 0 && nowMs >= until {
		return true
	}
	return false
}

func (p *InMemoryGroupProvider) GetMemberRole(ctx context.Context, groupId, nxId string) (string, error) {
	p.mu.RLock()
	defer p.mu.RUnlock()

	groupMap, exists := p.members[groupId]
	if !exists {
		return "", fmt.Errorf("group %s not found", groupId)
	}
	role, found := groupMap[nxId]
	if !found {
		return "", fmt.Errorf("member %s not in group %s", nxId, groupId)
	}
	return role, nil
}

func (p *InMemoryGroupProvider) GetGroupPermissions(ctx context.Context, groupId string) (string, string, error) {
	p.mu.RLock()
	defer p.mu.RUnlock()

	perms, exists := p.permissions[groupId]
	if !exists {
		return "EVERYONE", "EVERYONE", nil
	}
	return perms[0], perms[1], nil
}

func (p *InMemoryGroupProvider) SetGroupPermissions(ctx context.Context, groupId, sendPerm, replyPerm string) error {
	p.mu.Lock()
	defer p.mu.Unlock()

	p.permissions[groupId] = [2]string{sendPerm, replyPerm}
	return nil
}

func (p *InMemoryGroupProvider) GetGroupMembers(ctx context.Context, groupId string) ([]string, error) {
	p.mu.RLock()
	defer p.mu.RUnlock()

	groupMap, exists := p.members[groupId]
	if !exists {
		return nil, fmt.Errorf("group %s not found", groupId)
	}

	result := make([]string, 0, len(groupMap))
	for member := range groupMap {
		result = append(result, member)
	}
	return result, nil
}

func (p *InMemoryGroupProvider) IsMember(ctx context.Context, groupId string, nxId string) (bool, error) {
	p.mu.RLock()
	defer p.mu.RUnlock()

	groupMap, exists := p.members[groupId]
	if !exists {
		return false, nil
	}
	_, found := groupMap[nxId]
	return found, nil
}

func (p *InMemoryGroupProvider) AddMember(ctx context.Context, groupId, nxId, role string) error {
	p.mu.Lock()
	defer p.mu.Unlock()

	if _, exists := p.members[groupId]; !exists {
		p.members[groupId] = make(map[string]string)
	}
	p.members[groupId][nxId] = role
	return nil
}

func (p *InMemoryGroupProvider) RemoveMember(ctx context.Context, groupId, nxId string) error {
	p.mu.Lock()
	defer p.mu.Unlock()

	if groupMap, exists := p.members[groupId]; exists {
		delete(groupMap, nxId)
	}
	return nil
}

// RedisGroupProvider wraps Redis caching for scalable group lookups.
type RedisGroupProvider struct {
	client   *redis.Client
	fallback GroupMembershipProvider
	ttl      time.Duration
}

func NewRedisGroupProvider(client *redis.Client, fallback GroupMembershipProvider) *RedisGroupProvider {
	return &RedisGroupProvider{
		client:   client,
		fallback: fallback,
		ttl:      1 * time.Hour,
	}
}

func (p *RedisGroupProvider) GetGroupMembers(ctx context.Context, groupId string) ([]string, error) {
	if p.client != nil {
		key := "group:" + groupId + ":members"
		members, err := p.client.SMembers(ctx, key).Result()
		if err == nil && len(members) > 0 {
			return members, nil
		}
	}

	if p.fallback != nil {
		members, err := p.fallback.GetGroupMembers(ctx, groupId)
		if err == nil && len(members) > 0 && p.client != nil {
			key := "group:" + groupId + ":members"
			pipe := p.client.Pipeline()
			for _, m := range members {
				pipe.SAdd(ctx, key, m)
			}
			pipe.Expire(ctx, key, p.ttl)
			_, _ = pipe.Exec(ctx)
		}
		return members, err
	}

	return nil, fmt.Errorf("group %s members unavailable", groupId)
}

func (p *RedisGroupProvider) IsMember(ctx context.Context, groupId string, nxId string) (bool, error) {
	if p.client != nil {
		key := "group:" + groupId + ":members"
		isMember, err := p.client.SIsMember(ctx, key, nxId).Result()
		if err == nil {
			return isMember, nil
		}
	}

	if p.fallback != nil {
		return p.fallback.IsMember(ctx, groupId, nxId)
	}
	return false, nil
}

func (p *RedisGroupProvider) AddMember(ctx context.Context, groupId, nxId, role string) error {
	if p.client != nil {
		key := "group:" + groupId + ":members"
		p.client.SAdd(ctx, key, nxId)
		p.client.Expire(ctx, key, p.ttl)
	}
	if p.fallback != nil {
		return p.fallback.AddMember(ctx, groupId, nxId, role)
	}
	return nil
}

func (p *RedisGroupProvider) RemoveMember(ctx context.Context, groupId, nxId string) error {
	if p.client != nil {
		key := "group:" + groupId + ":members"
		p.client.SRem(ctx, key, nxId)
	}
	if p.fallback != nil {
		return p.fallback.RemoveMember(ctx, groupId, nxId)
	}
	return nil
}

func (p *RedisGroupProvider) GetMemberRole(ctx context.Context, groupId, nxId string) (string, error) {
	if p.fallback != nil {
		return p.fallback.GetMemberRole(ctx, groupId, nxId)
	}
	return "MEMBER", nil
}

func (p *RedisGroupProvider) GetGroupPermissions(ctx context.Context, groupId string) (string, string, error) {
	if p.fallback != nil {
		return p.fallback.GetGroupPermissions(ctx, groupId)
	}
	return "EVERYONE", "EVERYONE", nil
}

func (p *RedisGroupProvider) SetGroupPermissions(ctx context.Context, groupId, sendPerm, replyPerm string) error {
	if p.fallback != nil {
		return p.fallback.SetGroupPermissions(ctx, groupId, sendPerm, replyPerm)
	}
	return nil
}

func (p *RedisGroupProvider) CanMemberSendText(ctx context.Context, groupId, nxId string, nowMs int64) bool {
	if checker, ok := p.fallback.(GroupRestrictionChecker); ok {
		return checker.CanMemberSendText(ctx, groupId, nxId, nowMs)
	}
	return true
}
