#!/usr/bin/env python3
"""
iphone-control daemon ctl.sock 持久客户端。
stdin 读 JSON op（每行一个），stdout 写 JSON 响应（每行一个）。
java ctlSockSend() 只需管道 IO，无进程启动开销。

协议:
  → {"op":"tap","x":207,"y":450}
  ← {"kind":"text","text":"已点击 (207,450)","outcome":{}}
"""
import socket, json, os, sys, select

SOCK_PATH = os.path.expanduser("~/.local/share/iphone-control/ctl.sock")

def main():
    try:
        s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        s.connect(SOCK_PATH)
        s.settimeout(None)  # 阻塞读
    except Exception as e:
        print(json.dumps({"kind":"error","message":f"ctl.sock connect failed: {e}"}), flush=True)
        sys.exit(1)

    # 循环读 stdin → 发 sock → 读响应 → stdout
    while True:
        try:
            line = sys.stdin.readline()
            if not line:
                break  # stdin 关闭
            req = line.strip()
            if not req:
                continue

            s.sendall((req + "\n").encode())

            # 读响应（daemon 每行一个 JSON，可能分多个 recv）
            buf = b""
            deadline = 3.0
            import time
            t0 = time.time()
            while time.time() - t0 < deadline:
                r, _, _ = select.select([s], [], [], 0.5)
                if s in r:
                    data = s.recv(8192)
                    if not data:
                        break
                    buf += data
                    # 找到完整行
                    if b"\n" in buf:
                        break
            resp = buf.decode(errors='replace').strip()
            # daemon 可能回多行（异常时），只取第一行
            first_line = resp.split("\n")[0] if resp else '{"kind":"error","message":"no response"}'
            print(first_line, flush=True)
        except Exception as e:
            print(json.dumps({"kind":"error","message":str(e)}), flush=True)

    s.close()

if __name__ == "__main__":
    main()
