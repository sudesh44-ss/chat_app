package groups

const (
	RoleAdmin  = "ADMIN"
	RoleMember = "MEMBER"

	PermEveryone   = "EVERYONE"
	// InfoPermissionEveryone: any member may edit the group title/about/avatar.
	InfoPermissionEveryone = "EVERYONE"
	// InfoPermissionAdminsOnly: only admins may edit the group title/about/avatar.
	InfoPermissionAdminsOnly = "ADMINS_ONLY"
	PermAdminsOnly = "ADMINS_ONLY"

	// HistoryModeTextOnly lets a newcomer read earlier text while earlier media stays expired.
	HistoryModeTextOnly = "TEXT_ONLY"
	// HistoryModeHidden (default) hides all earlier messages from a newcomer.
	HistoryModeHidden = "HIDDEN"

	StateActive  = "ACTIVE"
	StateLeft    = "LEFT"
	StateRemoved = "REMOVED"

	MaxGroupMembers = 256
)

type GroupMember struct {
	UserNxID        string `json:"user_nx_id"`
	DisplayName     string `json:"display_name"`
	AvatarUrl       string `json:"avatar_url,omitempty"`
	PublicKeyHex    string `json:"public_key_hex,omitempty"`
	DhKeyHex        string `json:"dh_key_hex,omitempty"`
	Role            string `json:"role"`
	CustomTitle     string `json:"custom_title,omitempty"`
	RemainAnonymous bool   `json:"remain_anonymous,omitempty"`
	AddedByNxID     string `json:"added_by_nx_id,omitempty"`
	AddedByName     string `json:"added_by_name,omitempty"`
	JoinedAt        int64  `json:"joined_at"`
	MembershipState string `json:"membership_state"`
}

// ForumTopic represents a sub-thread inside a group when Topics (Forum Mode) is active.
type ForumTopic struct {
	TopicID         string `json:"topic_id"`
	Title           string `json:"title"`
	IconEmoji       string `json:"icon_emoji,omitempty"`
	PinnedMessageID string `json:"pinned_message_id,omitempty"`
	CreatedAt       int64  `json:"created_at"`
}

// MemberRestriction defines granular Telegram-style posting capabilities for a non-admin member.
type MemberRestriction struct {
	UserNxID        string `json:"user_nx_id"`
	CanSendText     bool   `json:"can_send_text"`
	CanSendMedia    bool   `json:"can_send_media"`
	CanSendLinks    bool   `json:"can_send_links"`
	CanCreatePolls  bool   `json:"can_create_polls"`
	RestrictedUntil int64  `json:"restricted_until"` // 0 = permanent while restricted; >0 = Unix epoch ms
}

type GroupRecord struct {
	GroupID         string         `json:"group_id"`
	Title           string         `json:"title"`
	Description     string         `json:"description"`
	AvatarUrl       string         `json:"avatar_url,omitempty"`
	InviteToken     string         `json:"invite_token"`
	CreatorNxID     string         `json:"creator_nx_id"`
	CreatorName     string         `json:"creator_name"`
	AddedByNxID     string         `json:"added_by_nx_id,omitempty"`
	AddedByName     string         `json:"added_by_name,omitempty"`
	SendPermission  string         `json:"send_permission"`
	ReplyPermission string         `json:"reply_permission"`
	// NewMemberHistoryMode is TEXT_ONLY or HIDDEN; controls pre-join visibility for newcomers.
	NewMemberHistoryMode string `json:"new_member_history_mode"`
	// RoleEpoch is monotonic: every role / permission / invite change bumps it so a stale offline
	// admin action can be rejected instead of overwriting newer state.
	RoleEpoch int64 `json:"role_epoch"`
	// ApproveNewMembers keeps joiners in an admin approval queue (no Sender Key until approved).
	ApproveNewMembers bool `json:"approve_new_members"`
	// SlowModeSeconds throttles how often a non-admin member may post (0 = off).
	SlowModeSeconds int64 `json:"slow_mode_seconds"`
	// InfoPermission is EVERYONE or ADMINS_ONLY: who may edit the group title/about/avatar.
	InfoPermission      string               `json:"info_permission"`
	PendingJoins        []string             `json:"pending_joins,omitempty"`
	TopicsEnabled       bool                 `json:"topics_enabled"`
	HideServiceMessages bool                 `json:"hide_service_messages"`
	RulesText           string               `json:"rules_text,omitempty"`
	Topics              []ForumTopic         `json:"topics,omitempty"`
	Restrictions        []MemberRestriction  `json:"restrictions,omitempty"`
	CreatedAt           int64                `json:"created_at"`
	UpdatedAt           int64                `json:"updated_at"`
	Members             []*GroupMember       `json:"members"`
}

// UpdatePowerSettingsRequest toggles Forum Topics mode, service message cleanup, or group rules.
type UpdatePowerSettingsRequest struct {
	GroupID             string `json:"group_id"`
	TopicsEnabled       *bool  `json:"topics_enabled,omitempty"`
	HideServiceMessages *bool  `json:"hide_service_messages,omitempty"`
	RulesText           *string `json:"rules_text,omitempty"`
	RoleEpoch           int64  `json:"role_epoch,omitempty"`
}

// CreateTopicRequest adds a named Forum Topic inside a group.
type CreateTopicRequest struct {
	GroupID   string `json:"group_id"`
	TopicID   string `json:"topic_id,omitempty"`
	Title     string `json:"title"`
	IconEmoji string `json:"icon_emoji,omitempty"`
}

// UpdateAdminBadgeRequest configures an admin's custom role title (founder-only) or Anonymous Admin mode.
type UpdateAdminBadgeRequest struct {
	GroupID         string  `json:"group_id"`
	TargetNxID      string  `json:"target_nx_id"`
	CustomTitle     *string `json:"custom_title,omitempty"`
	RemainAnonymous *bool   `json:"remain_anonymous,omitempty"`
}

// RestrictMemberRequest sets granular member permissions without kicking from the group.
type RestrictMemberRequest struct {
	GroupID         string `json:"group_id"`
	TargetNxID      string `json:"target_nx_id"`
	CanSendText     bool   `json:"can_send_text"`
	CanSendMedia    bool   `json:"can_send_media"`
	CanSendLinks    bool   `json:"can_send_links"`
	CanCreatePolls  bool   `json:"can_create_polls"`
	DurationSeconds int64  `json:"duration_seconds"` // 0 = permanent, 3600 = 1h, 86400 = 24h, 604800 = 7d
}

type CreateGroupRequest struct {
	GroupID              string   `json:"group_id,omitempty"`
	Title                string   `json:"title"`
	Description          string   `json:"description,omitempty"`
	AvatarUrl            string   `json:"avatar_url,omitempty"`
	MemberNxIDs          []string `json:"member_nx_ids"`
	SendPermission       string   `json:"send_permission,omitempty"`
	ReplyPermission      string   `json:"reply_permission,omitempty"`
	NewMemberHistoryMode string   `json:"new_member_history_mode,omitempty"`
}

// PendingGroupInvite holds a group addition from an unknown/unconnected user until accepted.
type PendingGroupInvite struct {
	InviteID    string `json:"invite_id"`
	GroupID     string `json:"group_id"`
	GroupTitle  string `json:"group_title"`
	MemberCount int    `json:"member_count"`
	InviterNxID string `json:"inviter_nx_id"`
	InviterName string `json:"inviter_name"`
	CreatedAt   int64  `json:"created_at"`
}

// GroupInviteRespondRequest handles ACCEPT, DELETE, or BLOCK on a pending group message request.
type GroupInviteRespondRequest struct {
	GroupID string `json:"group_id"`
	Action  string `json:"action"` // ACCEPT, DELETE, BLOCK
}

type AddMembersRequest struct {
	GroupID                string   `json:"group_id"`
	MemberNxIDs            []string `json:"member_nx_ids"`
	RequireAcceptIfUnknown bool     `json:"require_accept_if_unknown,omitempty"`
}

type UpdatePermissionsRequest struct {
	GroupID              string `json:"group_id"`
	SendPermission       string `json:"send_permission"`
	ReplyPermission      string `json:"reply_permission"`
	NewMemberHistoryMode string `json:"new_member_history_mode,omitempty"`
	RoleEpoch            int64  `json:"role_epoch,omitempty"`
}

// UpdateInfoPermissionRequest controls who may edit the group title, about and avatar.
type UpdateInfoPermissionRequest struct {
	GroupID        string `json:"group_id"`
	InfoPermission string `json:"info_permission"`
	RoleEpoch      int64  `json:"role_epoch,omitempty"`
}

// SlowModeRequest sets the per-member posting interval for a group (admins are never throttled).
type SlowModeRequest struct {
	GroupID         string `json:"group_id"`
	SlowModeSeconds int64  `json:"slow_mode_seconds"`
	RoleEpoch       int64  `json:"role_epoch,omitempty"`
}

type InviteResetRequest struct {
	GroupID   string `json:"group_id"`
	RoleEpoch int64  `json:"role_epoch,omitempty"`
}

type InviteApprovalSettingsRequest struct {
	GroupID           string `json:"group_id"`
	ApproveNewMembers bool   `json:"approve_new_members"`
	RoleEpoch         int64  `json:"role_epoch,omitempty"`
}

type InviteApproveRequest struct {
	GroupID     string   `json:"group_id"`
	MemberNxIDs []string `json:"member_nx_ids"`
	RoleEpoch   int64    `json:"role_epoch,omitempty"`
}

// InviteDeclineRequest drops waiting joiners from the admin approval queue without admitting them.
type InviteDeclineRequest struct {
	GroupID     string   `json:"group_id"`
	MemberNxIDs []string `json:"member_nx_ids"`
	RoleEpoch   int64    `json:"role_epoch,omitempty"`
}

// JoinGroupRequest is a client joining through an invite link. The presented token is compared with
// the rotated token (or with the group's stored token when no rotation has happened yet).
type JoinGroupRequest struct {
	GroupID     string `json:"group_id"`
	InviteToken string `json:"invite_token"`
}

// GroupReceiptRequest carries a per-member high-watermark instead of one row per message.
type GroupReceiptRequest struct {
	GroupID string `json:"group_id"`
	Seq     int64  `json:"seq"`
	Read    bool   `json:"read"`
}

type GroupReceiptResponse struct {
	GroupID   string `json:"group_id"`
	Seq       int64  `json:"seq"`
	Delivered int    `json:"delivered"`
	ReadCount int    `json:"read_count"`
	Total     int    `json:"total_members"`
	RoleEpoch int64  `json:"role_epoch"`
}

type UpdateGroupInfoRequest struct {
	GroupID     string `json:"group_id"`
	Title       string `json:"title,omitempty"`
	Description string `json:"description,omitempty"`
	AvatarUrl   string `json:"avatar_url,omitempty"`
}

type RemoveMembersRequest struct {
	GroupID     string   `json:"group_id"`
	MemberNxIDs []string `json:"member_nx_ids"`
}

type LeaveGroupRequest struct {
	GroupID string `json:"group_id"`
}

type GroupMediaRegisterRequest struct {
	GroupID    string `json:"group_id"`
	ObjectID   string `json:"object_id"`
	SHA256     string `json:"sha256"`
	TransferID string `json:"transfer_id,omitempty"`
	// Optional sanitized history fields: only the coarse category and display name are retained for
	// the pre-join stub. Object id / SHA-256 are never copied into the stub record.
	MediaCategory     string `json:"media_category,omitempty"`
	SenderDisplayName string `json:"sender_display_name,omitempty"`
	SentAt            int64  `json:"sent_at,omitempty"`
}

type GroupHistoryStubsRequest struct {
	GroupID  string `json:"group_id"`
	JoinedAt int64  `json:"joined_at"`
}

type GroupHistoryStubsResponse struct {
	GroupID              string             `json:"group_id"`
	NewMemberHistoryMode string             `json:"new_member_history_mode"`
	Stubs                []GroupHistoryStub `json:"stubs"`
	Count                int                `json:"count"`
}

type GroupMediaDownloadRequest struct {
	GroupID  string `json:"group_id"`
	ObjectID string `json:"object_id"`
}

type GroupMediaRefResponse struct {
	ObjectID           string `json:"object_id"`
	GroupID            string `json:"group_id"`
	SHA256             string `json:"sha256"`
	TransferID         string `json:"transfer_id,omitempty"`
	RemainingDownloads int    `json:"remaining_downloads"`
	TotalRecipients    int    `json:"total_recipients"`
	ExpiresAt          int64  `json:"expires_at"`
}

type GroupMediaDownloadResponse struct {
	ObjectID           string `json:"object_id"`
	RemainingDownloads int    `json:"remaining_downloads"`
	DeleteNow          bool   `json:"delete_now"`
	ExpiresAt          int64  `json:"expires_at"`
}

// GroupMediaSeedersRequest locates group peers that can serve a verified vault copy after the
// 20-day R2 buffer is gone.
type GroupMediaSeedersRequest struct {
	GroupID    string `json:"group_id"`
	ObjectID   string `json:"object_id,omitempty"`
	TransferID string `json:"transfer_id,omitempty"`
}

// GroupMediaSeedersResponse lists the original sender plus every group member that already holds the
// file. No URL, CEK or ciphertext is included - only NX IDs, already known to group members.
type GroupMediaSeedersResponse struct {
	ObjectID          string   `json:"object_id"`
	GroupID           string   `json:"group_id"`
	SHA256            string   `json:"sha256"`
	SenderNxID        string   `json:"sender_nx_id"`
	TransferID        string   `json:"transfer_id,omitempty"`
	Seeders           []string `json:"seeders"`
	ExpiresAt         int64    `json:"expires_at"`
	AvailableInBuffer bool     `json:"available_in_buffer"`
}
