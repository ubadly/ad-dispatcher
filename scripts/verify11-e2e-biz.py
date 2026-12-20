#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
端到端业务主链路验证：登录 → 分组 → 上传素材 → 下载校验 → 设备注册/审核 →
策略下发 → plan_hash 幂等 → 心跳 → 缓存上报 → 策略详情 → 下载名额 → 业务日志。

不依赖 MQTT 连通性（当前离线也能跑通），也不修改仓库内任何文件。
用法：
    python3 scripts/verify11-e2e-biz.py [base_url]
默认 base_url = http://127.0.0.1（若 nginx 映射到别的端口，如 28080，请显式传入）。
"""
import hashlib
import hmac
import json
import sys
import time
import urllib.error
import urllib.request
import uuid

BASE = (sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1").rstrip("/")
CRLF = chr(13) + chr(10)
DQUOTE = chr(34)

# 1x1 红色 PNG，避免依赖外部文件
PNG = bytes.fromhex(
    "89504e470d0a1a0a0000000d4948445200000001000000010802000000907753"
    "de0000000c4944415408d763f8cfc000000301010018dd8db00000000049454e44ae426082"
)

results = []


def req(method, path, body=None, token=None, secret=None, sn=None, raw=None, headers=None):
    data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
    r = urllib.request.Request(BASE + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    if secret and sn:
        ts = str(int(time.time()))
        payload = method + "\n" + path + "\n" + ts + "\n" + hashlib.sha256(data or b"").hexdigest()
        sig = hmac.new(secret.encode(), payload.encode(), hashlib.sha256).hexdigest()
        r.add_header("X-Device-Sn", sn)
        r.add_header("X-Device-Timestamp", ts)
        r.add_header("X-Device-Sign", sig)
    for k, v in (headers or {}).items():
        r.add_header(k, v)
    try:
        resp = urllib.request.urlopen(r, timeout=20)
        return resp.status, resp.read()
    except urllib.error.HTTPError as e:
        return e.code, e.read()


def j(b):
    return json.loads(b.decode())


def chk(name, cond, extra=""):
    results.append((name, bool(cond)))
    print(("PASS " if cond else "FAIL ") + name + (("  " + str(extra)) if extra != "" else ""))


def main():
    # 1 登录
    s, b = req("POST", "/api/admin/login", {"username": "admin", "password": "admin123"})
    tok = j(b).get("data", {}).get("token", "")
    chk("管理员登录", s == 200 and tok)
    if not tok:
        return

    # 2 分组
    s, b = req("POST", "/api/admin/groups", {"name": "E2EGROUP"}, tok)
    chk("创建分组", s == 200, j(b).get("msg"))
    s, b = req("GET", "/api/admin/groups", None, tok)
    gid = next((g["id"] for g in j(b)["data"]["list"] if g["name"] == "E2EGROUP"), None)
    chk("分组出现在列表", gid is not None)

    # 3 上传素材（multipart）
    boundary = "----e2e" + uuid.uuid4().hex
    body = b"".join([
        ("--" + boundary + CRLF).encode(),
        b'Content-Disposition: form-data; name="file"; filename="e2e.png"' + b"\r\n",
        b"Content-Type: image/png" + b"\r\n\r\n",
        PNG,
        (CRLF + "--" + boundary + CRLF).encode(),
        ("Content-Disposition: form-data; name=" + DQUOTE + "name" + DQUOTE + CRLF + CRLF + "E2EASSET").encode(),
        (CRLF + "--" + boundary + "--" + CRLF).encode(),
    ])
    s, b = req("POST", "/api/admin/assets", raw=body, token=tok,
               headers={"Content-Type": "multipart/form-data; boundary=" + boundary})
    chk("上传素材", s == 200, j(b).get("msg"))
    s, b = req("GET", "/api/admin/assets?size=100", None, tok)
    asset = next((a for a in j(b)["data"]["list"] if a["name"] == "E2EASSET"), None)
    chk("素材出现在列表", asset is not None, asset and asset["asset_hash"][:12])

    # 4 素材下载（与后台同域，无需签名）
    s, data = req("GET", "/api/asset/" + asset["asset_hash"])
    chk("素材下载内容一致", s == 200 and data == PNG, "size=%d" % len(data))

    # 5 设备注册
    sn = "E2EBIZ" + uuid.uuid4().hex[:8].upper()
    s, b = req("POST", "/api/device/bootstrap", {"sn": sn, "name": "E2ETERM"})
    d = j(b)["data"]
    secret = d["device_secret"]
    chk("设备 bootstrap 拿到密钥", s == 200 and secret)
    chk("未审核不下发策略", d.get("plan") is None and d["plan_status"] == "pending")

    # 6 审核
    s, b = req("GET", "/api/admin/devices?status=0&size=100", None, tok)
    dev = next((x for x in j(b)["data"]["list"] if x["sn"] == sn), None)
    chk("设备进入待审核", dev is not None)
    s, b = req("POST", "/api/admin/devices/%d/approve" % dev["id"], {}, tok)
    chk("审核通过", s == 200, j(b).get("msg"))

    # 7 创建策略 + 设备入组
    plan_body = {
        "name": "E2EPLAN", "scope_type": 1, "group_id": gid, "device_id": None, "enabled": True,
        "slots": [{
            "date_type": 0, "weekdays": [1, 2, 3, 4, 5, 6, 7], "date": "",
            "start_time": "00:00", "end_time": "23:59", "preload": True, "enabled": True,
            "items": [{"type": 1, "asset_hash": asset["asset_hash"], "duration": 8}],
        }],
    }
    s, b = req("POST", "/api/admin/plans", plan_body, tok)
    chk("创建策略", s == 200, j(b).get("msg"))
    s, b = req("PUT", "/api/admin/devices/%d" % dev["id"],
               {"name": "E2ETERM", "remark": "", "group_id": gid}, tok)
    chk("设备分配分组", s == 200, j(b).get("msg"))

    # 8 策略下发与幂等
    s, b = req("POST", "/api/device/bootstrap", {"sn": sn, "plan_hash": ""})
    d2 = j(b)["data"]
    plan = d2.get("plan")
    chk("审核后下发策略", d2["plan_status"] == "changed" and plan is not None)
    ph = plan.get("plan_hash") if plan else ""
    s, b = req("POST", "/api/device/bootstrap", {"sn": sn, "plan_hash": ph})
    chk("plan_hash 未变返回 unchanged", j(b)["data"]["plan_status"] == "unchanged")

    # 9 心跳 / 缓存上报
    s, b = req("POST", "/api/device/heartbeat",
               {"online": True, "cache_size": 1024, "available_storage": 999,
                "total_storage": 4096, "current_plan_hash": ph}, secret=secret, sn=sn)
    hd = j(b)["data"]
    chk("心跳上报", s == 200 and "heartbeat_interval" in hd, "status=" + str(hd.get("status")))
    s, b = req("POST", "/api/device/report/cache",
               {"cached": [asset["asset_hash"]], "sizes": {asset["asset_hash"]: len(PNG)},
                "downloading": {}, "cleared": []}, secret=secret, sn=sn)
    chk("缓存清单上报", s == 200, j(b).get("msg"))

    # 10 策略详情展示缓存状态
    s, b = req("GET", "/api/admin/plans", None, tok)
    pid = next((p["id"] for p in j(b)["data"]["list"] if p["name"] == "E2EPLAN"), None)
    s, b = req("GET", "/api/admin/plans/%d/detail" % pid, None, tok)
    det = j(b)["data"]
    devs = det.get("devices") or []
    items = (devs[0].get("items") if devs else []) or []
    chk("策略详情含生效设备", len(devs) == 1)
    chk("详情显示已缓存 100%", any(i.get("state") == 0 and i.get("progress") == 100 for i in items))

    # 11 下载名额
    s, b = req("POST", "/api/device/download/acquire", {"plan_hash": ""}, secret=secret, sn=sn)
    chk("申请下载名额", s == 200 and "allowed" in j(b)["data"])
    s, b = req("POST", "/api/device/download/release", {"plan_hash": ""}, secret=secret, sn=sn)
    chk("释放下载名额", s == 200)

    # 12 禁用后不再下发策略
    s, b = req("POST", "/api/admin/devices/%d/disable" % dev["id"], {}, tok)
    chk("禁用设备", s == 200)
    s, b = req("POST", "/api/device/bootstrap", {"sn": sn})
    d3 = j(b)["data"]
    chk("禁用后不下发策略", d3.get("plan_status") == "disabled" and d3.get("plan") is None)

    # 13 鉴权
    s, b = req("GET", "/api/admin/devices")
    chk("管理接口需登录", s == 401 or j(b).get("code") == 401)
    s, b = req("POST", "/api/device/heartbeat", {"online": True}, secret="wrong", sn=sn)
    chk("设备错误签名被拒", s == 401 or j(b).get("code") == 401)

    # 14 业务日志
    s, b = req("GET", "/api/admin/logs?size=30", None, tok)
    logs = j(b)["data"]["list"]
    types = sorted(set(l["event_type"] for l in logs))
    chk("业务日志有记录", len(logs) > 0, ",".join(types))

    passed = sum(1 for _, c in results if c)
    print("")
    print("RESULT %d/%d" % (passed, len(results)))
    print("测试数据 SN=%s GID=%s PID=%s（可手动清理）" % (sn, gid, pid))
    return 0 if passed == len(results) else 1


if __name__ == "__main__":
    sys.exit(main())
