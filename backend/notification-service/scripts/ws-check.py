import asyncio, json, sys, hmac, hashlib, base64, time
import websockets

SECRET = b"demo-secret-key-for-hs256-must-be-32-bytes-long"

def b64u(b):
    return base64.urlsafe_b64encode(b).rstrip(b"=")

def make_jwt(sub="20210001", issuer="campus-auth", exp_sec=7200):
    header = b64u(json.dumps({"alg":"HS256","typ":"JWT"},separators=(",",":")).encode())
    now = int(time.time())
    payload = b64u(json.dumps({"sub":sub,"iss":issuer,"iat":now,"exp":now+exp_sec},
                              separators=(",",":")).encode())
    signing_input = header + b"." + payload
    sig = hmac.new(SECRET, signing_input, hashlib.sha256).digest()
    return (signing_input + b"." + b64u(sig)).decode()

async def main():
    token = make_jwt()
    uri = f"ws://localhost:18087/ws/notify?token={token}"
    async with websockets.connect(uri) as ws:
        print("[PASS] WS 连接建立（JWT 握手通过）")
        await ws.send(json.dumps({"type": "PING"}))
        pong = await asyncio.wait_for(ws.recv(), timeout=5)
        print("[PASS] 心跳响应:", pong)

        # 触发一条推送：由另一个协程在外部 curl 太繁琐，这里用 HTTP 库发
        import urllib.request
        body = json.dumps({"templateCode":"WARNING_NOTIFY","receiverIds":[20210001],
                           "channels":["INBOX","WS"],
                           "vars":{"studentName":"张三","days":3}}).encode()
        req = urllib.request.Request("http://localhost:18087/api/notify/send", data=body,
              headers={"Content-Type":"application/json","X-Internal-Token":"demo-internal-token"})
        with urllib.request.urlopen(req, timeout=10) as resp:
            print("[info] 发送结果:", resp.read().decode()[:160])

        frame = await asyncio.wait_for(ws.recv(), timeout=8)
        obj = json.loads(frame)
        ok = obj.get("msgType") == "WARNING" and "payload" in obj and obj["msgId"]
        print("[PASS] 收到推送帧:" if ok else "[FAIL] 帧结构不符:", frame[:200])
        print("  msgType=%s msgId=%s title=%s" % (obj.get("msgType"), obj.get("msgId"),
              obj.get("payload",{}).get("title")))
    # 无效 token 应被拒
    try:
        async with websockets.connect("ws://localhost:18087/ws/notify?token=bad.token.here") as ws2:
            print("[FAIL] 无效 token 竟然连上了")
    except Exception as e:
        print("[PASS] 无效 token 被拒:", type(e).__name__)

asyncio.run(main())
