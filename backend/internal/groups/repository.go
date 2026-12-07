package groups

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"sync"
	"time"

	"nexa/wire/internal/identity"
)

var (
	ErrGroupNotFound       = errors.New("group not found")
	ErrUnauthorizedAction  = errors.New("admin privileges required for this group action")
	ErrNotGroupMember      = errors.New("user is not an active member of this group")
	ErrGroupMemberLimitHit = errors.New("group member limit reached")
	ErrInvalidPermission   = errors.New("invalid group permission value")
)

type GroupRepository interface {
	CreateGroup(ctx context.Context, creatorNxID string, req CreateGroupRequest) (*GroupRecord, error)
	GetGroup(ctx context.Context, groupID string, viewerNxID string) (*GroupRecord, error)
	ListGroupsForUser(ctx context.Context, nxID string) ([]*GroupRecord, error)
	AddMembers(ctx context.Context, actorNxID string, groupID string, memberNxIDs []string) (*GroupRecord, []*GroupMember, error)
	UpdatePermissions(ctx context.Context, actorNxID string, groupID string, sendPerm string, replyPerm string, historyMode string) (*GroupRecord, error)
	UpdateInfo(ctx context.Context, actorNxID string, groupID string, title string, description string, avatarUrl string) (*GroupRecord, error)
	// UpdateInfoPermission sets who may edit the group info (EVERYONE or ADMINS_ONLY).
	UpdateInfoPermission(ctx context.Context, actorNxID string, groupID string, infoPerm string) (*GroupRecord, error)

	// connection.GroupMembershipProvider methods for Hub routing authorization
	GetGroupMembers(ctx context.Context, groupId string) ([]string, error)
	IsMember(ctx context.Context, groupId string, nxId string) (bool, error)
	GetMemberRole(ctx context.Context, groupId, nxId string) (string, error)
	AddMember(ctx context.Context, groupId, nxId, role string) error
	RemoveMember(ctx context.Context, groupId, nxId string) error
	GetGroupPermissions(ctx context.Context, groupId string) (string, string, error)
	SetGroupPermissions(ctx context.Context, groupId, sendPerm, replyPerm string) error
}

type MemoryRepository struct {
	mu           sync.RWMutex
	identityRepo identity.IdentityRepository
	groups       map[string]*GroupRecord
}

func NewMemoryRepository(identityRepo identity.IdentityRepository) *MemoryRepository {
	return &MemoryRepository{
		identityRepo: identityRepo,
		groups:       make(map[string]*GroupRecord),
	}
}

func (r *MemoryRepository) resolveProfile(nxID string) (name, avatar, pubHex, dhHex string) {
	name = nxID
	if r.identityRepo != nil {
		if acc, ok := r.identityRepo.GetAccountByNxID(nxID); ok && acc != nil {
			if strings.TrimSpace(acc.ProfileName) != "" {
				name = strings.TrimSpace(acc.ProfileName)
			}
			avatar = acc.AvatarUrl
			pubHex = acc.PublicKeyHex
			dhHex = acc.DhKeyHex
		}
	}
	return
}

func normalizePerm(p string) string {
	switch strings.ToUpper(strings.TrimSpace(p)) {
	case PermAdminsOnly:
		return PermAdminsOnly
	default:
		return PermEveryone
	}
}

// normalizeHistoryMode maps an incoming value to a known mode. Anything unrecognised fails closed
// to HIDDEN so an attacker or an outdated client can never accidentally reveal earlier messages.
// normalizeInfoPermission collapses anything unexpected to EVERYONE (WhatsApp default).
func normalizeInfoPermission(perm string) string {
	if strings.EqualFold(strings.TrimSpace(perm), InfoPermissionAdminsOnly) {
		return InfoPermissionAdminsOnly
	}
	return InfoPermissionEveryone
}

// memberHasRole reports whether nxID is an active member holding the given role.
func memberHasRole(rec *GroupRecord, nxID string, role string) bool {
	for _, m := range rec.Members {
		if m.UserNxID == nxID && m.MembershipState == StateActive && m.Role == role {
			return true
		}
	}
	return false
}

// canEditInfo: admins always can; everyone else only when the group allows it.
func canEditInfo(rec *GroupRecord, nxID string) bool {
	if memberHasRole(rec, nxID, RoleAdmin) {
		return true
	}
	if !memberHasRole(rec, nxID, RoleMember) {
		return false
	}
	return normalizeInfoPermission(rec.InfoPermission) == InfoPermissionEveryone
}

func normalizeHistoryMode(mode string) string {
	switch strings.ToUpper(strings.TrimSpace(mode)) {
	case HistoryModeTextOnly:
		return HistoryModeTextOnly
	default:
		return HistoryModeHidden
	}
}

// isKnownHistoryMode reports whether a non-empty wire value is one the server understands.
func isKnownHistoryMode(mode string) bool {
	switch strings.ToUpper(strings.TrimSpace(mode)) {
	case HistoryModeTextOnly, HistoryModeHidden:
		return true
	default:
		return false
	}
}

func cloneGroupForViewer(g *GroupRecord, viewerNxID string) *GroupRecord {
	membersCopy := make([]*GroupMember, 0, len(g.Members))
	addedByNx := g.CreatorNxID
	addedByName := g.CreatorName
	for _, m := range g.Members {
		cp := *m
		membersCopy = append(membersCopy, &cp)
		if m.UserNxID == viewerNxID && m.AddedByNxID != "" {
			addedByNx = m.AddedByNxID
			addedByName = m.AddedByName
		}
	}
	out := *g
	out.Members = membersCopy
	out.AddedByNxID = addedByNx
	out.AddedByName = addedByName
	return &out
}

func (r *MemoryRepository) CreateGroup(ctx context.Context, creatorNxID string, req CreateGroupRequest) (*GroupRecord, error) {
	title := strings.TrimSpace(req.Title)
	if title == "" {
		return nil, errors.New("group title is required")
	}

	groupID := strings.TrimSpace(req.GroupID)
	if groupID == "" {
		groupID = fmt.Sprintf("GRP-%d", time.Now().UnixNano())
	}

	creatorName, creatorAvatar, creatorPub, creatorDh := r.resolveProfile(creatorNxID)
	now := time.Now().UnixMilli()

	uniqueMembers := make(map[string]bool)
	uniqueMembers[creatorNxID] = true
	members := []*GroupMember{
		{
			UserNxID:        creatorNxID,
			DisplayName:     creatorName,
			AvatarUrl:       creatorAvatar,
			PublicKeyHex:    creatorPub,
			DhKeyHex:        creatorDh,
			Role:            RoleAdmin,
			AddedByNxID:     creatorNxID,
			AddedByName:     creatorName,
			JoinedAt:        now,
			MembershipState: StateActive,
		},
	}

	for _, rawID := range req.MemberNxIDs {
		mID := strings.TrimSpace(rawID)
		if mID == "" || uniqueMembers[mID] {
			continue
		}
		if len(members) >= MaxGroupMembers {
			return nil, ErrGroupMemberLimitHit
		}
		uniqueMembers[mID] = true
		mName, mAvatar, mPub, mDh := r.resolveProfile(mID)
		members = append(members, &GroupMember{
			UserNxID:        mID,
			DisplayName:     mName,
			AvatarUrl:       mAvatar,
			PublicKeyHex:    mPub,
			DhKeyHex:        mDh,
			Role:            RoleMember,
			AddedByNxID:     creatorNxID,
			AddedByName:     creatorName,
			JoinedAt:        now,
			MembershipState: StateActive,
		})
	}

	desc := strings.TrimSpace(req.Description)
	if desc == "" {
		desc = "NEXA Encrypted Group"
	}

	rec := &GroupRecord{
		GroupID:         groupID,
		Title:           title,
		Description:     desc,
		AvatarUrl:       strings.TrimSpace(req.AvatarUrl),
		InviteToken:     "nexa.me/join/" + groupID,
		CreatorNxID:     creatorNxID,
		CreatorName:     creatorName,
		AddedByNxID:     creatorNxID,
		AddedByName:     creatorName,
		SendPermission:  normalizePerm(req.SendPermission),
		ReplyPermission: normalizePerm(req.ReplyPermission),
		NewMemberHistoryMode: normalizeHistoryMode(req.NewMemberHistoryMode),
		CreatedAt:       now,
		UpdatedAt:       now,
		Members:         members,
	}

	r.mu.Lock()
	r.groups[groupID] = rec
	r.mu.Unlock()

	return cloneGroupForViewer(rec, creatorNxID), nil
}

func (r *MemoryRepository) GetGroup(ctx context.Context, groupID string, viewerNxID string) (*GroupRecord, error) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	rec, ok := r.groups[groupID]
	if !ok {
		return nil, ErrGroupNotFound
	}
	return cloneGroupForViewer(rec, viewerNxID), nil
}

func (r *MemoryRepository) ListGroupsForUser(ctx context.Context, nxID string) ([]*GroupRecord, error) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	var list []*GroupRecord
	for _, rec := range r.groups {
		for _, m := range rec.Members {
			if m.UserNxID == nxID && m.MembershipState == StateActive {
				list = append(list, cloneGroupForViewer(rec, nxID))
				break
			}
		}
	}
	return list, nil
}

func (r *MemoryRepository) AddMembers(ctx context.Context, actorNxID string, groupID string, memberNxIDs []string) (*GroupRecord, []*GroupMember, error) {
	r.mu.Lock()
	defer r.mu.Unlock()

	rec, ok := r.groups[groupID]
	if !ok {
		return nil, nil, ErrGroupNotFound
	}

	isAdmin := false
	existing := make(map[string]*GroupMember)
	activeCount := 0
	for _, m := range rec.Members {
		existing[m.UserNxID] = m
		if m.MembershipState == StateActive {
			activeCount++
			if m.UserNxID == actorNxID && m.Role == RoleAdmin {
				isAdmin = true
			}
		}
	}
	if !isAdmin {
		return nil, nil, ErrUnauthorizedAction
	}

	actorName, _, _, _ := r.resolveProfile(actorNxID)
	now := time.Now().UnixMilli()
	var added []*GroupMember

	for _, rawID := range memberNxIDs {
		mID := strings.TrimSpace(rawID)
		if mID == "" {
			continue
		}
		if prev, found := existing[mID]; found {
			if prev.MembershipState == StateActive {
				continue
			}
			prev.MembershipState = StateActive
			prev.JoinedAt = now
			prev.AddedByNxID = actorNxID
			prev.AddedByName = actorName
			cp := *prev
			added = append(added, &cp)
			activeCount++
			continue
		}
		if activeCount >= MaxGroupMembers {
			return nil, nil, ErrGroupMemberLimitHit
		}
		mName, mAvatar, mPub, mDh := r.resolveProfile(mID)
		nm := &GroupMember{
			UserNxID:        mID,
			DisplayName:     mName,
			AvatarUrl:       mAvatar,
			PublicKeyHex:    mPub,
			DhKeyHex:        mDh,
			Role:            RoleMember,
			AddedByNxID:     actorNxID,
			AddedByName:     actorName,
			JoinedAt:        now,
			MembershipState: StateActive,
		}
		rec.Members = append(rec.Members, nm)
		existing[mID] = nm
		cp := *nm
		added = append(added, &cp)
		activeCount++
	}
	rec.UpdatedAt = now
	return cloneGroupForViewer(rec, actorNxID), added, nil
}

func (r *MemoryRepository) UpdatePermissions(ctx context.Context, actorNxID string, groupID string, sendPerm string, replyPerm string, historyMode string) (*GroupRecord, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	rec, ok := r.groups[groupID]
	if !ok {
		return nil, ErrGroupNotFound
	}
	if !canEditInfo(rec, actorNxID) {
		return nil, ErrUnauthorizedAction
	}
	rec.SendPermission = normalizePerm(sendPerm)
	rec.ReplyPermission = normalizePerm(replyPerm)
	// An empty value means "leave unchanged" so older clients keep working; a non-empty but unknown
	// value is rejected rather than silently persisted.
	if strings.TrimSpace(historyMode) != "" {
		if !isKnownHistoryMode(historyMode) {
			return nil, ErrInvalidPermission
		}
		rec.NewMemberHistoryMode = normalizeHistoryMode(historyMode)
	} else if rec.NewMemberHistoryMode == "" {
		rec.NewMemberHistoryMode = HistoryModeHidden
	}
	rec.UpdatedAt = time.Now().UnixMilli()
	return cloneGroupForViewer(rec, actorNxID), nil
}

// UpdateInfoPermission lets an admin switch who may edit the group title/about/avatar.
func (r *MemoryRepository) UpdateInfoPermission(ctx context.Context, actorNxID string, groupID string, infoPerm string) (*GroupRecord, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	rec, ok := r.groups[groupID]
	if !ok {
		return nil, ErrGroupNotFound
	}
	if !memberHasRole(rec, actorNxID, RoleAdmin) {
		return nil, ErrUnauthorizedAction
	}
	rec.InfoPermission = normalizeInfoPermission(infoPerm)
	rec.UpdatedAt = time.Now().UnixMilli()
	return cloneGroupForViewer(rec, actorNxID), nil
}

func (r *MemoryRepository) UpdateInfo(ctx context.Context, actorNxID string, groupID string, title string, description string, avatarUrl string) (*GroupRecord, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	rec, ok := r.groups[groupID]
	if !ok {
		return nil, ErrGroupNotFound
	}
	if !canEditInfo(rec, actorNxID) {
		return nil, ErrUnauthorizedAction
	}
	if t := strings.TrimSpace(title); t != "" {
		rec.Title = t
	}
	if d := strings.TrimSpace(description); d != "" {
		rec.Description = d
	}
	if avatarUrl != "" {
		rec.AvatarUrl = avatarUrl
	}
	rec.UpdatedAt = time.Now().UnixMilli()
	return cloneGroupForViewer(rec, actorNxID), nil
}

// LoadGovernance returns the persisted governance slice for a group.
func (r *MemoryRepository) LoadGovernance(ctx context.Context, groupID string) (GovernanceState, error) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	rec, ok := r.groups[groupID]
	if !ok {
		return GovernanceState{}, ErrGroupNotFound
	}
	return GovernanceState{
		RoleEpoch:         rec.RoleEpoch,
		ApproveNewMembers: rec.ApproveNewMembers,
		InviteToken:       rec.InviteToken,
		SlowModeSeconds:   rec.SlowModeSeconds,
	}, nil
}

// SaveGovernance persists the durable governance slice on the in-memory group record.
func (r *MemoryRepository) SaveGovernance(ctx context.Context, groupID string, state GovernanceState) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	rec, ok := r.groups[groupID]
	if !ok {
		return ErrGroupNotFound
	}
	if state.RoleEpoch > rec.RoleEpoch {
		rec.RoleEpoch = state.RoleEpoch
	}
	rec.ApproveNewMembers = state.ApproveNewMembers
	rec.SlowModeSeconds = state.SlowModeSeconds
	if strings.TrimSpace(state.InviteToken) != "" {
		rec.InviteToken = strings.TrimSpace(state.InviteToken)
	}
	rec.UpdatedAt = time.Now().UnixMilli()
	return nil
}

func (r *MemoryRepository) GetGroupMembers(ctx context.Context, groupId string) ([]string, error) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	rec, ok := r.groups[groupId]
	if !ok {
		return nil, ErrGroupNotFound
	}
	out := make([]string, 0, len(rec.Members))
	for _, m := range rec.Members {
		if m.MembershipState == StateActive {
			out = append(out, m.UserNxID)
		}
	}
	return out, nil
}

func (r *MemoryRepository) IsMember(ctx context.Context, groupId string, nxId string) (bool, error) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	rec, ok := r.groups[groupId]
	if !ok {
		return false, nil
	}
	for _, m := range rec.Members {
		if m.UserNxID == nxId && m.MembershipState == StateActive {
			return true, nil
		}
	}
	return false, nil
}

func (r *MemoryRepository) GetMemberRole(ctx context.Context, groupId, nxId string) (string, error) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	rec, ok := r.groups[groupId]
	if !ok {
		return "", ErrGroupNotFound
	}
	for _, m := range rec.Members {
		if m.UserNxID == nxId && m.MembershipState == StateActive {
			return m.Role, nil
		}
	}
	return "", ErrNotGroupMember
}

func (r *MemoryRepository) AddMember(ctx context.Context, groupId, nxId, role string) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	rec, ok := r.groups[groupId]
	if !ok {
		now := time.Now().UnixMilli()
		rec = &GroupRecord{
			GroupID:         groupId,
			Title:           groupId,
			Description:     "NEXA Encrypted Group",
			InviteToken:     "nexa.me/join/" + groupId,
			CreatorNxID:     nxId,
			CreatorName:     nxId,
			SendPermission:  PermEveryone,
			ReplyPermission: PermEveryone,
			CreatedAt:       now,
			UpdatedAt:       now,
		}
		r.groups[groupId] = rec
	}
	for _, m := range rec.Members {
		if m.UserNxID == nxId {
			m.Role = role
			m.MembershipState = StateActive
			return nil
		}
	}
	name, avatar, pub, dh := r.resolveProfile(nxId)
	rec.Members = append(rec.Members, &GroupMember{
		UserNxID:        nxId,
		DisplayName:     name,
		AvatarUrl:       avatar,
		PublicKeyHex:    pub,
		DhKeyHex:        dh,
		Role:            role,
		JoinedAt:        time.Now().UnixMilli(),
		MembershipState: StateActive,
	})
	return nil
}

func (r *MemoryRepository) RemoveMember(ctx context.Context, groupId, nxId string) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	rec, ok := r.groups[groupId]
	if !ok {
		return nil
	}
	for _, m := range rec.Members {
		if m.UserNxID == nxId {
			m.MembershipState = StateRemoved
		}
	}
	return nil
}

func (r *MemoryRepository) GetGroupPermissions(ctx context.Context, groupId string) (string, string, error) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	rec, ok := r.groups[groupId]
	if !ok {
		return PermEveryone, PermEveryone, nil
	}
	return rec.SendPermission, rec.ReplyPermission, nil
}

func (r *MemoryRepository) SetGroupPermissions(ctx context.Context, groupId, sendPerm, replyPerm string) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	rec, ok := r.groups[groupId]
	if !ok {
		return ErrGroupNotFound
	}
	rec.SendPermission = normalizePerm(sendPerm)
	rec.ReplyPermission = normalizePerm(replyPerm)
	rec.UpdatedAt = time.Now().UnixMilli()
	return nil
}
