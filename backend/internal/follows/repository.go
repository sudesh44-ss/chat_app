package follows

import (
	"context"
	"errors"
)

var (
	ErrSelfFollow         = errors.New("cannot follow self")
	ErrInvalidNxID        = errors.New("invalid NX-ID format")
	ErrUserNotFound       = errors.New("user not found")
	ErrBlockedByUser      = errors.New("cannot follow a blocked user")
	ErrFollowNotAllowed   = errors.New("target user only allows followers from contacts")
	ErrRequestNotFound    = errors.New("pending follow request not found")
	ErrInvalidPolicy      = errors.New("invalid follow policy")
)

// RelationshipChecker decouples follows from connections/blocks checks.
type RelationshipChecker interface {
	IsBlocked(ctx context.Context, userA, userB string) (bool, error)
	IsConnected(ctx context.Context, userA, userB string) (bool, error)
}

// FollowRepository persists directed follow relationships and follow privacy policies.
type FollowRepository interface {
	Follow(ctx context.Context, followerNxID, targetNxID string) (*FollowStats, FollowStatus, error)
	Unfollow(ctx context.Context, followerNxID, targetNxID string) (*FollowStats, error)
	AcceptFollowRequest(ctx context.Context, targetNxID, followerNxID string) (*FollowStats, error)
	RejectFollowRequest(ctx context.Context, targetNxID, followerNxID string) error
	GetFollowStats(ctx context.Context, viewerNxID, targetNxID string) (*FollowStats, error)
	ListFollowers(ctx context.Context, viewerNxID, targetNxID string, limit, offset int) ([]*FollowUserProfile, error)
	ListFollowing(ctx context.Context, viewerNxID, targetNxID string, limit, offset int) ([]*FollowUserProfile, error)
	ListIncomingFollowRequests(ctx context.Context, targetNxID string, limit, offset int) ([]*FollowUserProfile, error)
	GetFollowPolicy(ctx context.Context, nxID string) (FollowPolicy, error)
	SetFollowPolicy(ctx context.Context, nxID string, policy FollowPolicy) error
	IsMutualFollow(ctx context.Context, userA, userB string) (bool, error)
}
