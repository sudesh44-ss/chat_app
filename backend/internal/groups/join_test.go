package groups

import "testing"

func TestDecideJoin(t *testing.T) {
	cases := []struct {
		name        string
		tokenValid  bool
		alreadyMem  bool
		approval    bool
		atLimit     bool
		want        JoinDecision
	}{
		{"bad token is rejected", false, false, false, false, JoinRejected},
		{"bad token rejected even when full", false, false, true, true, JoinRejected},
		{"existing member is idempotent", true, true, true, false, JoinAlreadyMember},
		{"full group is rejected", true, false, false, true, JoinRejected},
		{"approval gate queues the join", true, false, true, false, JoinPendingApproval},
		{"open group admits immediately", true, false, false, false, JoinAdmitted},
	}
	for _, tc := range cases {
		if got := DecideJoin(tc.tokenValid, tc.alreadyMem, tc.approval, tc.atLimit); got != tc.want {
			t.Fatalf("%s: want %s, got %s", tc.name, tc.want, got)
		}
	}
}
