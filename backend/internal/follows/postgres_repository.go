package follows

import (
	"context"
	"fmt"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
	"nexa/wire/internal/identity"
)

type PostgresRepository struct {
	pool     *pgxpool.Pool
	accounts identity.IdentityRepository
	rel      RelationshipChecker
}

func NewPostgresRepository(pool *pgxpool.Pool, accounts identity.IdentityRepository, rel RelationshipChecker) *PostgresRepository {
	return &PostgresRepository{
		pool:     pool,
		accounts: accounts,
		rel:      rel,
	}
}

var _ FollowRepository = (*PostgresRepository)(nil)

func (r *PostgresRepository) EnsureSchema(ctx context.Context) error {
	stmts := []string{
		`CREATE TABLE IF NOT EXISTS nexa_follows (
			follower_nx_id TEXT NOT NULL,
			following_nx_id TEXT NOT NULL,
			status TEXT NOT NULL DEFAULT 'ACTIVE',
			created_at BIGINT NOT NULL,
			updated_at BIGINT NOT NULL,
			PRIMARY KEY (follower_nx_id, following_nx_id)
		)`,
		`CREATE INDEX IF NOT EXISTS idx_nexa_follows_following ON nexa_follows(following_nx_id, status)`,
		`CREATE INDEX IF NOT EXISTS idx_nexa_follows_follower ON nexa_follows(follower_nx_id, status)`,
		`CREATE TABLE IF NOT EXISTS nexa_follow_policies (
			nx_id TEXT PRIMARY KEY,
			follow_policy TEXT NOT NULL DEFAULT 'EVERYONE',
			updated_at BIGINT NOT NULL
		)`,
	}
	for _, s := range stmts {
		if _, err := r.pool.Exec(ctx, s); err != nil {
			return fmt.Errorf("follows schema init failed: %w", err)
		}
	}
	return nil
}

func (r *PostgresRepository) ensureAccountExists(ctx context.Context, targetNxID string) error {
	if !identity.IsValidNxID(targetNxID) {
		return ErrInvalidNxID
	}
	var exists bool
	err := r.pool.QueryRow(ctx, `SELECT EXISTS(SELECT 1 FROM accounts WHERE nx_id = $1)`, targetNxID).Scan(&exists)
	if err != nil {
		return err
	}
	if !exists {
		return ErrUserNotFound
	}
	return nil
}

func (r *PostgresRepository) Follow(ctx context.Context, followerNxID, targetNxID string) (*FollowStats, FollowStatus, error) {
	if followerNxID == targetNxID {
		return nil, "", ErrSelfFollow
	}
	if !identity.IsValidNxID(followerNxID) {
		return nil, "", ErrInvalidNxID
	}
	if err := r.ensureAccountExists(ctx, targetNxID); err != nil {
		return nil, "", err
	}
	if r.rel != nil {
		blocked, err := r.rel.IsBlocked(ctx, followerNxID, targetNxID)
		if err != nil {
			return nil, "", err
		}
		if blocked {
			return nil, "", ErrBlockedByUser
		}
	}

	policy, err := r.GetFollowPolicy(ctx, targetNxID)
	if err != nil {
		return nil, "", err
	}
	desired := FollowStatusActive
	switch policy {
	case FollowPolicyContactsOnly:
		connected := false
		if r.rel != nil {
			connected, err = r.rel.IsConnected(ctx, followerNxID, targetNxID)
			if err != nil {
				return nil, "", err
			}
		}
		if !connected {
			return nil, "", ErrFollowNotAllowed
		}
	case FollowPolicyRequireApproval:
		desired = FollowStatusPendingApproval
	}

	var currentStatus string
	err = r.pool.QueryRow(ctx,
		`SELECT status FROM nexa_follows WHERE follower_nx_id = $1 AND following_nx_id = $2`,
		followerNxID, targetNxID,
	).Scan(&currentStatus)
	if err == nil && currentStatus == string(FollowStatusActive) {
		desired = FollowStatusActive
	} else {
		now := time.Now().UnixMilli()
		_, err = r.pool.Exec(ctx, `
			INSERT INTO nexa_follows (follower_nx_id, following_nx_id, status, created_at, updated_at)
			VALUES ($1, $2, $3, $4, $4)
			ON CONFLICT (follower_nx_id, following_nx_id)
			DO UPDATE SET status = CASE WHEN nexa_follows.status = 'ACTIVE' THEN 'ACTIVE' ELSE EXCLUDED.status END,
			              updated_at = EXCLUDED.updated_at
		`, followerNxID, targetNxID, string(desired), now)
		if err != nil {
			return nil, "", err
		}
	}

	stats, err := r.GetFollowStats(ctx, followerNxID, targetNxID)
	if err != nil {
		return nil, "", err
	}
	return stats, stats.FollowStatus, nil
}

func (r *PostgresRepository) Unfollow(ctx context.Context, followerNxID, targetNxID string) (*FollowStats, error) {
	if followerNxID == targetNxID {
		return nil, ErrSelfFollow
	}
	if !identity.IsValidNxID(followerNxID) || !identity.IsValidNxID(targetNxID) {
		return nil, ErrInvalidNxID
	}
	_, err := r.pool.Exec(ctx,
		`DELETE FROM nexa_follows WHERE follower_nx_id = $1 AND following_nx_id = $2`,
		followerNxID, targetNxID,
	)
	if err != nil {
		return nil, err
	}
	return r.GetFollowStats(ctx, followerNxID, targetNxID)
}

func (r *PostgresRepository) AcceptFollowRequest(ctx context.Context, targetNxID, followerNxID string) (*FollowStats, error) {
	if !identity.IsValidNxID(targetNxID) || !identity.IsValidNxID(followerNxID) {
		return nil, ErrInvalidNxID
	}
	now := time.Now().UnixMilli()
	cmd, err := r.pool.Exec(ctx, `
		UPDATE nexa_follows SET status = 'ACTIVE', updated_at = $3
		WHERE follower_nx_id = $1 AND following_nx_id = $2 AND status = 'PENDING_APPROVAL'
	`, followerNxID, targetNxID, now)
	if err != nil {
		return nil, err
	}
	if cmd.RowsAffected() == 0 {
		return nil, ErrRequestNotFound
	}
	return r.GetFollowStats(ctx, targetNxID, followerNxID)
}

func (r *PostgresRepository) RejectFollowRequest(ctx context.Context, targetNxID, followerNxID string) error {
	if !identity.IsValidNxID(targetNxID) || !identity.IsValidNxID(followerNxID) {
		return ErrInvalidNxID
	}
	cmd, err := r.pool.Exec(ctx, `
		DELETE FROM nexa_follows
		WHERE follower_nx_id = $1 AND following_nx_id = $2 AND status = 'PENDING_APPROVAL'
	`, followerNxID, targetNxID)
	if err != nil {
		return err
	}
	if cmd.RowsAffected() == 0 {
		return ErrRequestNotFound
	}
	return nil
}

func (r *PostgresRepository) GetFollowStats(ctx context.Context, viewerNxID, targetNxID string) (*FollowStats, error) {
	if err := r.ensureAccountExists(ctx, targetNxID); err != nil {
		return nil, err
	}
	if r.rel != nil && viewerNxID != "" && viewerNxID != targetNxID {
		if blocked, _ := r.rel.IsBlocked(ctx, viewerNxID, targetNxID); blocked {
			return nil, ErrUserNotFound
		}
	}

	var followersCount, followingCount int
	if err := r.pool.QueryRow(ctx,
		`SELECT COUNT(*) FROM nexa_follows WHERE following_nx_id = $1 AND status = 'ACTIVE'`, targetNxID,
	).Scan(&followersCount); err != nil {
		return nil, err
	}
	if err := r.pool.QueryRow(ctx,
		`SELECT COUNT(*) FROM nexa_follows WHERE follower_nx_id = $1 AND status = 'ACTIVE'`, targetNxID,
	).Scan(&followingCount); err != nil {
		return nil, err
	}

	followStatus := FollowStatusNone
	isFollowing := false
	isFollowedBy := false
	if viewerNxID != "" && viewerNxID != targetNxID {
		var rawStatus string
		err := r.pool.QueryRow(ctx,
			`SELECT status FROM nexa_follows WHERE follower_nx_id = $1 AND following_nx_id = $2`,
			viewerNxID, targetNxID,
		).Scan(&rawStatus)
		if err == nil {
			followStatus = FollowStatus(rawStatus)
			isFollowing = followStatus == FollowStatusActive
		}
		var revExists bool
		_ = r.pool.QueryRow(ctx,
			`SELECT EXISTS(SELECT 1 FROM nexa_follows WHERE follower_nx_id = $1 AND following_nx_id = $2 AND status = 'ACTIVE')`,
			targetNxID, viewerNxID,
		).Scan(&revExists)
		isFollowedBy = revExists
	}

	policy, err := r.GetFollowPolicy(ctx, targetNxID)
	if err != nil {
		policy = FollowPolicyEveryone
	}

	return &FollowStats{
		NxID:           targetNxID,
		FollowersCount: followersCount,
		FollowingCount: followingCount,
		IsFollowing:    isFollowing,
		IsFollowedBy:   isFollowedBy,
		IsMutual:       isFollowing && isFollowedBy,
		FollowStatus:   followStatus,
		TargetPolicy:   policy,
	}, nil
}

func (r *PostgresRepository) ListFollowers(ctx context.Context, viewerNxID, targetNxID string, limit, offset int) ([]*FollowUserProfile, error) {
	return r.queryUserList(ctx, viewerNxID, `
		SELECT f.follower_nx_id, COALESCE(a.profile_name, f.follower_nx_id), COALESCE(a.avatar_url, ''), f.status, f.created_at
		FROM nexa_follows f
		LEFT JOIN accounts a ON a.nx_id = f.follower_nx_id
		WHERE f.following_nx_id = $1 AND f.status = 'ACTIVE'
		ORDER BY f.created_at DESC
		LIMIT $2 OFFSET $3
	`, targetNxID, limit, offset)
}

func (r *PostgresRepository) ListFollowing(ctx context.Context, viewerNxID, targetNxID string, limit, offset int) ([]*FollowUserProfile, error) {
	return r.queryUserList(ctx, viewerNxID, `
		SELECT f.following_nx_id, COALESCE(a.profile_name, f.following_nx_id), COALESCE(a.avatar_url, ''), f.status, f.created_at
		FROM nexa_follows f
		LEFT JOIN accounts a ON a.nx_id = f.following_nx_id
		WHERE f.follower_nx_id = $1 AND f.status = 'ACTIVE'
		ORDER BY f.created_at DESC
		LIMIT $2 OFFSET $3
	`, targetNxID, limit, offset)
}

func (r *PostgresRepository) ListIncomingFollowRequests(ctx context.Context, targetNxID string, limit, offset int) ([]*FollowUserProfile, error) {
	return r.queryUserList(ctx, targetNxID, `
		SELECT f.follower_nx_id, COALESCE(a.profile_name, f.follower_nx_id), COALESCE(a.avatar_url, ''), f.status, f.created_at
		FROM nexa_follows f
		LEFT JOIN accounts a ON a.nx_id = f.follower_nx_id
		WHERE f.following_nx_id = $1 AND f.status = 'PENDING_APPROVAL'
		ORDER BY f.created_at DESC
		LIMIT $2 OFFSET $3
	`, targetNxID, limit, offset)
}

func (r *PostgresRepository) queryUserList(ctx context.Context, viewerNxID, sqlQuery, targetNxID string, limit, offset int) ([]*FollowUserProfile, error) {
	if err := r.ensureAccountExists(ctx, targetNxID); err != nil {
		return nil, err
	}
	if limit <= 0 {
		limit = 50
	}
	if offset < 0 {
		offset = 0
	}
	rows, err := r.pool.Query(ctx, sqlQuery, targetNxID, limit, offset)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	var result []*FollowUserProfile
	for rows.Next() {
		var p FollowUserProfile
		var statusStr string
		if err := rows.Scan(&p.NxID, &p.DisplayName, &p.AvatarUrl, &statusStr, &p.CreatedAt); err != nil {
			return nil, err
		}
		p.Status = FollowStatus(statusStr)
		if strings.TrimSpace(p.DisplayName) == "" {
			p.DisplayName = p.NxID
		}
		if viewerNxID != "" && viewerNxID != p.NxID {
			_ = r.pool.QueryRow(ctx,
				`SELECT EXISTS(SELECT 1 FROM nexa_follows WHERE follower_nx_id = $1 AND following_nx_id = $2 AND status = 'ACTIVE')`,
				viewerNxID, p.NxID,
			).Scan(&p.IsFollowedByMe)
			_ = r.pool.QueryRow(ctx,
				`SELECT EXISTS(SELECT 1 FROM nexa_follows WHERE follower_nx_id = $1 AND following_nx_id = $2 AND status = 'ACTIVE')`,
				p.NxID, viewerNxID,
			).Scan(&p.FollowsMe)
			p.IsMutual = p.IsFollowedByMe && p.FollowsMe
		}
		result = append(result, &p)
	}
	if result == nil {
		result = []*FollowUserProfile{}
	}
	return result, nil
}

func (r *PostgresRepository) GetFollowPolicy(ctx context.Context, nxID string) (FollowPolicy, error) {
	var raw string
	err := r.pool.QueryRow(ctx, `SELECT follow_policy FROM nexa_follow_policies WHERE nx_id = $1`, nxID).Scan(&raw)
	if err == pgx.ErrNoRows {
		return FollowPolicyEveryone, nil
	}
	if err != nil {
		return FollowPolicyEveryone, err
	}
	if p, ok := ParseFollowPolicy(raw); ok {
		return p, nil
	}
	return FollowPolicyEveryone, nil
}

func (r *PostgresRepository) SetFollowPolicy(ctx context.Context, nxID string, policy FollowPolicy) error {
	if _, ok := ParseFollowPolicy(string(policy)); !ok {
		return ErrInvalidPolicy
	}
	now := time.Now().UnixMilli()
	_, err := r.pool.Exec(ctx, `
		INSERT INTO nexa_follow_policies (nx_id, follow_policy, updated_at)
		VALUES ($1, $2, $3)
		ON CONFLICT (nx_id) DO UPDATE SET follow_policy = EXCLUDED.follow_policy, updated_at = EXCLUDED.updated_at
	`, nxID, string(policy), now)
	return err
}

func (r *PostgresRepository) IsMutualFollow(ctx context.Context, userA, userB string) (bool, error) {
	if userA == "" || userB == "" || userA == userB {
		return false, nil
	}
	var mutual bool
	err := r.pool.QueryRow(ctx, `
		SELECT EXISTS(SELECT 1 FROM nexa_follows WHERE follower_nx_id = $1 AND following_nx_id = $2 AND status = 'ACTIVE')
		   AND EXISTS(SELECT 1 FROM nexa_follows WHERE follower_nx_id = $2 AND following_nx_id = $1 AND status = 'ACTIVE')
	`, userA, userB).Scan(&mutual)
	return mutual, err
}
