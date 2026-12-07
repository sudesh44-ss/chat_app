package follows

import "strings"

type FollowStatus string

const (
	FollowStatusNone            FollowStatus = "NONE"
	FollowStatusActive          FollowStatus = "ACTIVE"
	FollowStatusPendingApproval FollowStatus = "PENDING_APPROVAL"
)

type FollowPolicy string

const (
	FollowPolicyEveryone        FollowPolicy = "EVERYONE"
	FollowPolicyContactsOnly    FollowPolicy = "CONTACTS_ONLY"
	FollowPolicyRequireApproval FollowPolicy = "REQUIRE_APPROVAL"
)

func ParseFollowPolicy(raw string) (FollowPolicy, bool) {
	switch strings.ToUpper(strings.TrimSpace(raw)) {
	case string(FollowPolicyEveryone):
		return FollowPolicyEveryone, true
	case string(FollowPolicyContactsOnly):
		return FollowPolicyContactsOnly, true
	case string(FollowPolicyRequireApproval):
		return FollowPolicyRequireApproval, true
	default:
		return "", false
	}
}

type FollowEdge struct {
	FollowerNxID  string       `json:"follower_nx_id"`
	FollowingNxID string       `json:"following_nx_id"`
	Status        FollowStatus `json:"status"`
	CreatedAt     int64        `json:"created_at"`
	UpdatedAt     int64        `json:"updated_at"`
}

type FollowStats struct {
	NxID           string       `json:"nx_id"`
	FollowersCount int          `json:"followers_count"`
	FollowingCount int          `json:"following_count"`
	IsFollowing    bool         `json:"is_following"`
	IsFollowedBy   bool         `json:"is_followed_by"`
	IsMutual       bool         `json:"is_mutual"`
	FollowStatus   FollowStatus `json:"follow_status"`
	TargetPolicy   FollowPolicy `json:"target_policy"`
}

type FollowUserProfile struct {
	NxID           string       `json:"nx_id"`
	DisplayName    string       `json:"display_name"`
	AvatarUrl      string       `json:"avatar_url,omitempty"`
	Status         FollowStatus `json:"status"`
	IsFollowedByMe bool         `json:"is_followed_by_me"`
	FollowsMe      bool         `json:"follows_me"`
	IsMutual       bool         `json:"is_mutual"`
	CreatedAt      int64        `json:"created_at"`
}
