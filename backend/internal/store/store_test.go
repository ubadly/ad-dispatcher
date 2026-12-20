package store

import "testing"

// TestAPIOnlineWindowSeconds 验证在线窗口至少覆盖三个心跳周期且不少于 30 秒。
func TestAPIOnlineWindowSeconds(t *testing.T) {
	tests := []struct {
		name      string
		heartbeat int
		want      int
	}{
		{name: "ten seconds", heartbeat: 10, want: 30},
		{name: "twenty five seconds", heartbeat: 25, want: 75},
		{name: "below minimum", heartbeat: 1, want: 30},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			if got := apiOnlineWindowSeconds(tc.heartbeat); got != tc.want {
				t.Fatalf("apiOnlineWindowSeconds(%d) = %d, want %d", tc.heartbeat, got, tc.want)
			}
		})
	}
}

// TestOnlineSelectColsWindow 验证查询片段把动态窗口代入 cutoff 表达式。
func TestOnlineSelectColsWindow(t *testing.T) {
	got := onlineSelectCols(10)
	if want := "now() - interval '30 seconds'"; !contains(got, want) {
		t.Fatalf("onlineSelectCols(10) = %q, want substring %q", got, want)
	}
	if contains(got, "150 seconds") {
		t.Fatalf("onlineSelectCols should not use hardcoded 150 seconds window: %q", got)
	}
}

// TestDeviceListWhereFiltersStalePending 验证待审核超过 1 分钟未上报的设备不会出现在列表查询条件中。
func TestDeviceListWhereFiltersStalePending(t *testing.T) {
	where, args := deviceListWhere(nil, "")
	if !contains(where, "status <> 0") || !contains(where, "last_online_at >= now() - interval '1 minute'") {
		t.Fatalf("device where = %q, want pending freshness predicate", where)
	}
	if len(args) != 0 {
		t.Fatalf("args = %v, want none for empty status/keyword", args)
	}
}

// TestDeviceListWhereKeywordCoversIdentityFields 验证设备搜索覆盖 SN、名称、备注和 IP 字段。
func TestDeviceListWhereKeywordCoversIdentityFields(t *testing.T) {
	status := 1
	where, args := deviceListWhere(&status, "abc")
	for _, field := range []string{"sn ILIKE", "name ILIKE", "remark ILIKE", "ip ILIKE", "public_ip ILIKE", "groups"} {
		if !contains(where, field) {
			t.Fatalf("device where = %q, want substring %q", where, field)
		}
	}
	if len(args) != 2 || args[0] != status || args[1] != "%abc%" {
		t.Fatalf("args = %v, want [1 %%abc%%]", args)
	}
}

// TestPlanSearchWhereCoversNameHashGroupsAndDevices 验证策略搜索覆盖名称、hash、分组和设备标识。
func TestPlanSearchWhereCoversNameHashGroupsAndDevices(t *testing.T) {
	where, args := planSearchWhere("lobby")
	for _, field := range []string{"name ILIKE", "plan_hash ILIKE", "groups", "devices"} {
		if !contains(where, field) {
			t.Fatalf("plan where = %q, want substring %q", where, field)
		}
	}
	if len(args) != 1 || args[0] != "%lobby%" {
		t.Fatalf("args = %v, want [%%lobby%%]", args)
	}
}

// TestAssetSearchPredicateCoversNameRemarkAndHash 验证素材搜索覆盖名称、备注和 hash。
func TestAssetSearchPredicateCoversNameRemarkAndHash(t *testing.T) {
	predicate, args := assetSearchPredicate("deadbeef")
	for _, field := range []string{"name ILIKE", "remark ILIKE", "asset_hash ILIKE"} {
		if !contains(predicate, field) {
			t.Fatalf("asset predicate = %q, want substring %q", predicate, field)
		}
	}
	if len(args) != 1 || args[0] != "%deadbeef%" {
		t.Fatalf("args = %v, want [%%deadbeef%%]", args)
	}
}

func contains(s, sub string) bool {
	for i := 0; i+len(sub) <= len(s); i++ {
		if s[i:i+len(sub)] == sub {
			return true
		}
	}
	return false
}
