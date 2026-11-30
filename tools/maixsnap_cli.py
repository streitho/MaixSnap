#!/usr/bin/env python3
"""
MaixSnap Remote CLI — Deploy, run, monitor, and manage MaixCAM 2 Python scripts & AI models
on your Snapdragon 8 Gen 3+ phone over Wi-Fi or USB (adb forward tcp:8080 tcp:8080).
Zero external dependencies (Python 3 stdlib only).
"""
import argparse
import json
import sys
import urllib.parse
import urllib.request
from pathlib import Path


def req_json(base_url: str, path: str, method: str = "GET", body: bytes | None = None, headers: dict | None = None):
    url = base_url.rstrip("/") + path
    req = urllib.request.Request(url, data=body, method=method, headers=headers or {})
    with urllib.request.urlopen(req, timeout=60) as resp:
        raw = resp.read().decode("utf-8", errors="replace")
        try:
            return json.loads(raw)
        except json.JSONDecodeError:
            return {"raw": raw}


def main():
    p = argparse.ArgumentParser(description="MaixSnap Remote CLI (Wi-Fi / USB ADB)")
    p.add_argument("--host", default="http://127.0.0.1:8080", help="Phone URL (default http://127.0.0.1:8080 via adb forward)")
    sub = p.add_subparsers(dest="cmd", required=True)

    sub.add_parser("status", help="Show Snapdragon SoC, QNN NPU status, FPS, cameras & UARTs")
    sub.add_parser("stop", help="Stop currently running MaixPy script")

    p_ls = sub.add_parser("ls", help="List device files")
    p_ls.add_argument("dir", nargs="?", default="scripts", choices=["scripts", "models", "data"])

    p_run = sub.add_parser("run", help="Push and run a local MaixPy Python script on the phone")
    p_run.add_argument("script", help="Local .py script path")

    p_push = sub.add_parser("push", help="Upload one or more files to /root/scripts or /root/models")
    p_push.add_argument("--dir", default="models", choices=["scripts", "models", "data"])
    p_push.add_argument("files", nargs="+", help="Local file(s) to upload")

    p_be = sub.add_parser("backend", help="Set preferred Snapdragon AI accelerator backend")
    p_be.add_argument("name", choices=["qnn_htp", "qnn_gpu", "nnapi", "cpu"])

    args = p.parse_args()
    host = args.host if args.host.startswith("http") else f"http://{args.host}:8080"

    if args.cmd == "status":
        print(json.dumps(req_json(host, "/api/status"), indent=2))
    elif args.cmd == "stop":
        print(json.dumps(req_json(host, "/api/stop", method="POST"), indent=2))
    elif args.cmd == "ls":
        data = req_json(host, f"/api/files?dir={args.dir}")
        for f in data.get("files", []):
            print(f"{f['size']:>10}  {f['name']}")
    elif args.cmd == "run":
        path = Path(args.script)
        code = path.read_bytes()
        res = req_json(
            host,
            f"/api/run?name={urllib.parse.quote(path.name)}",
            method="POST",
            body=code,
            headers={"X-Script-Name": path.name},
        )
        print(json.dumps(res, indent=2))
    elif args.cmd == "push":
        for fstr in args.files:
            fp = Path(fstr)
            if not fp.exists():
                print(f"Missing file: {fp}", file=sys.stderr)
                continue
            res = req_json(
                host,
                f"/api/file?dir={args.dir}&name={urllib.parse.quote(fp.name)}",
                method="POST",
                body=fp.read_bytes(),
            )
            print(f"Uploaded {fp.name} -> /root/{args.dir}/{fp.name}: {res}")
    elif args.cmd == "backend":
        res = req_json(
            host,
            "/api/backend",
            method="POST",
            body=json.dumps({"backend": args.name}).encode("utf-8"),
            headers={"Content-Type": "application/json"},
        )
        print(json.dumps(res, indent=2))


if __name__ == "__main__":
    main()
