package groups

import (
	"context"
	"fmt"
	"strings"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"
	"nexa/wire/internal/identity"
)

type PostgresRepository struct {
	pool         *pgxpool.Pool
	identityRepo identity.IdentityRepository
}

func NewPostgresRepository(pool *pgxpool.Pool, identityRepo identity.IdentityRepository) *PostgresRepository {
	return &PostgresRepository{
		pool:         pool,
		identityRepo: identityRepo,
	}
}

func (r *PostgresRepository) EnsureSchema(ctx context.Context) error {
	stmts := []string{
		`CREATE TABLE IF NOT EXISTS nexa_groups (
			group_id TEXT PRIMARY KEY,
			title TEXT NOT NULL,
			description TEXT NOT NULL DEFAULT '',
			avatar_url TEXT NOT NULL DEFAULT '',
			invite_token TEXT NOT NULL DEFAULT '',
			creator_nx_id TEXT NOT NULL,
			creator_name TEXT NOT NULL DEFAULT '',
			send_permission TEXT NOT NULL DEFAULT 'EVERYONE',
			reply_permission TEXT NOT NULL DEFAULT 'EVERYONE',
			new_member_history_mode TEXT NOT NULL DEFAULT 'HIDDEN',
			info_permission TEXT NOT NULL DEFAULT 'EVERYONE',
			role_epoch BIGINT NOT NULL DEFAULT 0,
			approve_new_members BOOLEAN NOT NULL DEFAULT FALSE,
			slow_mode_seconds BIGINT NOT NULL DEFAULT 0,
			created_at BIGINT NOT NULL,
			updated_at BIGINT NOT NULL
		)`,
		`CREATE TABLE IF NOT EXISTS nexa_group_members (
			group_id TEXT NOT NULL REFERENCES nexa_groups(group_id) ON DELETE CASCADE,
			user_nx_id TEXT NOT NULL,
			display_name TEXT NOT NULL DEFAULT '',
			avatar_url TEXT NOT NULL DEFAULT '',
			role TEXT NOT NULL DEFAULT 'MEMBER',
			added_by_nx_id TEXT NOT NULL DEFAULT '',
			added_by_name TEXT NOT NULL DEFAULT '',
			joined_at BIGINT NOT NULL,
			membership_state TEXT NOT NULL DEFAULT 'ACTIVE',
			PRIMARY KEY (group_id, user_nx_id)
		)`,
		`CREATE INDEX IF NOT EXISTS idx_nexa_group_members_user ON nexa_group_members(user_nx_id, membership_state)`,
		`ALTER TABLE nexa_groups ADD COLUMN IF NOT EXISTS new_member_history_mode TEXT NOT NULL DEFAULT 'HIDDEN'`,
		`ALTER TABLE nexa_groups ADD COLUMN IF NOT EXISTS info_permission TEXT NOT NULL DEFAULT 'EVERYONE'`,
		`ALTER TABLE nexa_groups ADD COLUMN IF NOT EXISTS role_epoch BIGINT NOT NULL DEFAULT 0`,
		`ALTER TABLE nexa_groups ADD COLUMN IF NOT EXISTS approve_new_members BOOLEAN NOT NULL DEFAULT FALSE`,
		`ALTER TABLE nexa_groups ADD COLUMN IF NOT EXISTS slow_mode_seconds BIGINT NOT NULL DEFAULT 0`,
	}
	for _, s := range stmts {
		if _, err := r.pool.Exec(ctx, s); err != nil {
			return fmt.Errorf("groups schema init failed: %w", err)
		}
	}
	return nil
}

func (r *PostgresRepository) resolveProfile(nxID string) (name, avatar, pubHex, dhHex string) {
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

func (r *PostgresRepository) CreateGroup(ctx context.Context, creatorNxID string, req CreateGroupRequest) (*GroupRecord, error) {
	title := strings.TrimSpace(req.Title)
	if title == "" {
		return nil, fmt.Errorf("group title is required")
	}
	groupID := strings.TrimSpace(req.GroupID)
	if groupID == "" {
		groupID = fmt.Sprintf("GRP-%d", time.Now().UnixNano())
	}
	creatorName, creatorAvatar, _, _ := r.resolveProfile(creatorNxID)
	now := time.Now().UnixMilli()
	desc := strings.TrimSpace(req.Description)
	if desc == "" {
		desc = "NEXA Encrypted Group"
	}
	sendPerm := normalizePerm(req.SendPermission)
	replyPerm := normalizePerm(req.ReplyPermission)
	inviteTok := "nexa.me/join/" + groupID

	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return nil, err
	}
	defer tx.Rollback(ctx)

	_, err = tx.Exec(ctx,
		`INSERT INTO nexa_groups (group_id, title, description, avatar_url, invite_token, creator_nx_id, creator_name, send_permission, reply_permission, new_member_history_mode, created_at, updated_at)
		 VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12)`,
		groupID, title, desc, strings.TrimSpace(req.AvatarUrl), inviteTok, creatorNxID, creatorName, sendPerm, replyPerm, normalizeHistoryMode(req.NewMemberHistoryMode), now, now,
	)
	if err != nil {
		return nil, err
	}

	seen := map[string]bool{creatorNxID: true}
	_, err = tx.Exec(ctx,
		`INSERT INTO nexa_group_members (group_id, user_nx_id, display_name, avatar_url, role, added_by_nx_id, added_by_name, joined_at, membership_state)
		 VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)`,
		groupID, creatorNxID, creatorName, creatorAvatar, RoleAdmin, creatorNxID, creatorName, now, StateActive,
	)
	if err != nil {
		return nil, err
	}

	count := 1
	for _, rawID := range req.MemberNxIDs {
		mID := strings.TrimSpace(rawID)
		if mID == "" || seen[mID] {
			continue
		}
		if count >= MaxGroupMembers {
			return nil, ErrGroupMemberLimitHit
		}
		seen[mID] = true
		mName, mAvatar, _, _ := r.resolveProfile(mID)
		_, err = tx.Exec(ctx,
			`INSERT INTO nexa_group_members (group_id, user_nx_id, display_name, avatar_url, role, added_by_nx_id, added_by_name, joined_at, membership_state)
			 VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)`,
			groupID, mID, mName, mAvatar, RoleMember, creatorNxID, creatorName, now, StateActive,
		)
		if err != nil {
			return nil, err
		}
		count++
	}

	if err := tx.Commit(ctx); err != nil {
		return nil, err
	}
	return r.GetGroup(ctx, groupID, creatorNxID)
}

func (r *PostgresRepository) GetGroup(ctx context.Context, groupID string, viewerNxID string) (*GroupRecord, error) {
	var rec GroupRecord
	err := r.pool.QueryRow(ctx,
		`SELECT group_id, title, description, avatar_url, invite_token, creator_nx_id, creator_name, send_permission, reply_permission, new_member_history_mode, info_permission, role_epoch, approve_new_members, slow_mode_seconds, created_at, updated_at
		 FROM nexa_groups WHERE group_id = $1`,
		groupID,
	).Scan(
		&rec.GroupID, &rec.Title, &rec.Description, &rec.AvatarUrl, &rec.InviteToken,
		&rec.CreatorNxID, &rec.CreatorName, &rec.SendPermission, &rec.ReplyPermission,
		&rec.NewMemberHistoryMode, &rec.InfoPermission, &rec.RoleEpoch, &rec.ApproveNewMembers, &rec.SlowModeSeconds,
		&rec.CreatedAt, &rec.UpdatedAt,
	)
	if err != nil {
		return nil, ErrGroupNotFound
	}

	rows, err := r.pool.Query(ctx,
		`SELECT user_nx_id, display_name, avatar_url, role, added_by_nx_id, added_by_name, joined_at, membership_state
		 FROM nexa_group_members WHERE group_id = $1 ORDER BY joined_at ASC`,
		groupID,
	)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	rec.AddedByNxID = rec.CreatorNxID
	rec.AddedByName = rec.CreatorName
	for rows.Next() {
		var m GroupMember
		if scanErr := rows.Scan(&m.UserNxID, &m.DisplayName, &m.AvatarUrl, &m.Role, &m.AddedByNxID, &m.AddedByName, &m.JoinedAt, &m.MembershipState); scanErr == nil {
			liveName, liveAvatar, pubHex, dhHex := r.resolveProfile(m.UserNxID)
			if m.DisplayName == "" || m.DisplayName == m.UserNxID {
				m.DisplayName = liveName
			}
			if m.AvatarUrl == "" {
				m.AvatarUrl = liveAvatar
			}
			m.PublicKeyHex = pubHex
			m.DhKeyHex = dhHex
			if m.UserNxID == viewerNxID && m.AddedByNxID != "" {
				rec.AddedByNxID = m.AddedByNxID
				rec.AddedByName = m.AddedByName
			}
			rec.Members = append(rec.Members, &m)
		}
	}
	return &rec, nil
}

func (r *PostgresRepository) ListGroupsForUser(ctx context.Context, nxID string) ([]*GroupRecord, error) {
	rows, err := r.pool.Query(ctx,
		`SELECT g.group_id
		 FROM nexa_groups g
		 INNER JOIN nexa_group_members m ON g.group_id = m.group_id
		 WHERE m.user_nx_id = $1 AND m.membership_state = 'ACTIVE'
		 ORDER BY g.updated_at DESC`,
		nxID,
	)
	if err != nil {
		return nil, err
	}
	var ids []string
	for rows.Next() {
		var gid string
		if rows.Scan(&gid) == nil {
			ids = append(ids, gid)
		}
	}
	rows.Close()

	var result []*GroupRecord
	for _, gid := range ids {
		if g, err := r.GetGroup(ctx, gid, nxID); err == nil {
			result = append(result, g)
		}
	}
	return result, nil
}

func (r *PostgresRepository) AddMembers(ctx context.Context, actorNxID string, groupID string, memberNxIDs []string) (*GroupRecord, []*GroupMember, error) {
	role, err := r.GetMemberRole(ctx, groupID, actorNxID)
	if err != nil || role != RoleAdmin {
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
		mName, mAvatar, mPub, mDh := r.resolveProfile(mID)
		_, execErr := r.pool.Exec(ctx,
			`INSERT INTO nexa_group_members (group_id, user_nx_id, display_name, avatar_url, role, added_by_nx_id, added_by_name, joined_at, membership_state)
			 VALUES ($1, $2, $3, $4, 'MEMBER', $5, $6, $7, 'ACTIVE')
			 ON CONFLICT (group_id, user_nx_id) DO UPDATE SET
			   membership_state = 'ACTIVE', added_by_nx_id = $5, added_by_name = $6, joined_at = $7`,
			groupID, mID, mName, mAvatar, actorNxID, actorName, now,
		)
		if execErr == nil {
			added = append(added, &GroupMember{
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
			})
		}
	}
	_, _ = r.pool.Exec(ctx, `UPDATE nexa_groups SET updated_at = $1 WHERE group_id = $2`, now, groupID)
	rec, err := r.GetGroup(ctx, groupID, actorNxID)
	return rec, added, err
}

func (r *PostgresRepository) UpdatePermissions(ctx context.Context, actorNxID string, groupID string, sendPerm string, replyPerm string, historyMode string) (*GroupRecord, error) {
	role, err := r.GetMemberRole(ctx, groupID, actorNxID)
	if err != nil || role != RoleAdmin {
		return nil, ErrUnauthorizedAction
	}
	if strings.TrimSpace(historyMode) != "" && !isKnownHistoryMode(historyMode) {
		return nil, ErrInvalidPermission
	}
	if err := r.SetGroupPermissions(ctx, groupID, sendPerm, replyPerm); err != nil {
		return nil, err
	}
	if strings.TrimSpace(historyMode) != "" {
		if _, err := r.pool.Exec(ctx,
			`UPDATE nexa_groups SET new_member_history_mode = $1, updated_at = $2 WHERE group_id = $3`,
			normalizeHistoryMode(historyMode), time.Now().UnixMilli(), groupID,
		); err != nil {
			return nil, err
		}
	}
	return r.GetGroup(ctx, groupID, actorNxID)
}

// UpdateInfoPermission lets an admin switch who may edit the group title/about/avatar.
func (r *PostgresRepository) UpdateInfoPermission(ctx context.Context, actorNxID string, groupID string, infoPerm string) (*GroupRecord, error) {
	role, err := r.GetMemberRole(ctx, groupID, actorNxID)
	if err != nil || role != RoleAdmin {
		return nil, ErrUnauthorizedAction
	}
	if _, err := r.pool.Exec(ctx,
		`UPDATE nexa_groups SET info_permission = $1, updated_at = $2 WHERE group_id = $3`,
		normalizeInfoPermission(infoPerm), time.Now().UnixMilli(), groupID,
	); err != nil {
		return nil, err
	}
	return r.GetGroup(ctx, groupID, actorNxID)
}

func (r *PostgresRepository) UpdateInfo(ctx context.Context, actorNxID string, groupID string, title string, description string, avatarUrl string) (*GroupRecord, error) {
	role, err := r.GetMemberRole(ctx, groupID, actorNxID)
	if err != nil {
		return nil, ErrUnauthorizedAction
	}
	if role != RoleAdmin {
		// Non-admins may only edit when the group allows everyone to change the info.
		rec, recErr := r.GetGroup(ctx, groupID, actorNxID)
		if recErr != nil {
			return nil, ErrUnauthorizedAction
		}
		if !canEditInfo(rec, actorNxID) {
			return nil, ErrUnauthorizedAction
		}
	}
	now := time.Now().UnixMilli()
	_, err = r.pool.Exec(ctx,
		`UPDATE nexa_groups
		 SET title = COALESCE(NULLIF($1, ''), title),
		     description = COALESCE(NULLIF($2, ''), description),
		     avatar_url = COALESCE(NULLIF($3, ''), avatar_url),
		     updated_at = $4
		 WHERE group_id = $5`,
		strings.TrimSpace(title), strings.TrimSpace(description), strings.TrimSpace(avatarUrl), now, groupID,
	)
	if err != nil {
		return nil, err
	}
	return r.GetGroup(ctx, groupID, actorNxID)
}

// LoadGovernance restores the durable governance slice (epoch, approval gate, rotated invite token)
// from the group row so a process restart cannot reset it.
func (r *PostgresRepository) LoadGovernance(ctx context.Context, groupID string) (GovernanceState, error) {
	var state GovernanceState
	err := r.pool.QueryRow(ctx,
		`SELECT role_epoch, approve_new_members, invite_token, slow_mode_seconds FROM nexa_groups WHERE group_id = $1`,
		groupID,
	).Scan(&state.RoleEpoch, &state.ApproveNewMembers, &state.InviteToken, &state.SlowModeSeconds)
	if err != nil {
		return GovernanceState{}, ErrGroupNotFound
	}
	return state, nil
}

// SaveGovernance persists the durable governance slice; the epoch only ever moves forward.
func (r *PostgresRepository) SaveGovernance(ctx context.Context, groupID string, state GovernanceState) error {
	_, err := r.pool.Exec(ctx,
		`UPDATE nexa_groups
		 SET role_epoch = GREATEST(role_epoch, $1),
		     approve_new_members = $2,
		     invite_token = COALESCE(NULLIF($3, ''), invite_token),
		     slow_mode_seconds = $4,
		     updated_at = $5
		 WHERE group_id = $6`,
		state.RoleEpoch, state.ApproveNewMembers, strings.TrimSpace(state.InviteToken),
		state.SlowModeSeconds, time.Now().UnixMilli(), groupID,
	)
	return err
}

func (r *PostgresRepository) GetGroupMembers(ctx context.Context, groupId string) ([]string, error) {
	rows, err := r.pool.Query(ctx,
		`SELECT user_nx_id FROM nexa_group_members WHERE group_id = $1 AND membership_state = 'ACTIVE'`,
		groupId,
	)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var members []string
	for rows.Next() {
		var m string
		if rows.Scan(&m) == nil {
			members = append(members, m)
		}
	}
	return members, nil
}

func (r *PostgresRepository) IsMember(ctx context.Context, groupId string, nxId string) (bool, error) {
	var exists bool
	err := r.pool.QueryRow(ctx,
		`SELECT EXISTS(SELECT 1 FROM nexa_group_members WHERE group_id = $1 AND user_nx_id = $2 AND membership_state = 'ACTIVE')`,
		groupId, nxId,
	).Scan(&exists)
	return exists, err
}

func (r *PostgresRepository) GetMemberRole(ctx context.Context, groupId, nxId string) (string, error) {
	var role string
	err := r.pool.QueryRow(ctx,
		`SELECT role FROM nexa_group_members WHERE group_id = $1 AND user_nx_id = $2 AND membership_state = 'ACTIVE'`,
		groupId, nxId,
	).Scan(&role)
	if err != nil {
		return "", ErrNotGroupMember
	}
	return role, nil
}

func (r *PostgresRepository) AddMember(ctx context.Context, groupId, nxId, role string) error {
	now := time.Now().UnixMilli()
	name, avatar, _, _ := r.resolveProfile(nxId)
	_, err := r.pool.Exec(ctx,
		`INSERT INTO nexa_group_members (group_id, user_nx_id, display_name, avatar_url, role, joined_at, membership_state)
		 VALUES ($1, $2, $3, $4, $5, $6, 'ACTIVE')
		 ON CONFLICT (group_id, user_nx_id) DO UPDATE SET role = $5, membership_state = 'ACTIVE'`,
		groupId, nxId, name, avatar, role, now,
	)
	return err
}

func (r *PostgresRepository) RemoveMember(ctx context.Context, groupId, nxId string) error {
	_, err := r.pool.Exec(ctx,
		`UPDATE nexa_group_members SET membership_state = 'REMOVED' WHERE group_id = $1 AND user_nx_id = $2`,
		groupId, nxId,
	)
	return err
}

func (r *PostgresRepository) GetGroupPermissions(ctx context.Context, groupId string) (string, string, error) {
	var sendPerm, replyPerm string
	err := r.pool.QueryRow(ctx,
		`SELECT send_permission, reply_permission FROM nexa_groups WHERE group_id = $1`,
		groupId,
	).Scan(&sendPerm, &replyPerm)
	if err != nil {
		return PermEveryone, PermEveryone, nil
	}
	return sendPerm, replyPerm, nil
}

func (r *PostgresRepository) SetGroupPermissions(ctx context.Context, groupId, sendPerm, replyPerm string) error {
	_, err := r.pool.Exec(ctx,
		`UPDATE nexa_groups SET send_permission = $1, reply_permission = $2, updated_at = $3 WHERE group_id = $4`,
		normalizePerm(sendPerm), normalizePerm(replyPerm), time.Now().UnixMilli(), groupId,
	)
	return err
}
