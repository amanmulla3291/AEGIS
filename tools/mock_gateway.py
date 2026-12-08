#!/usr/bin/env python3
"""
AEGIS mock mgmt01 gateway - stdlib only, no FastAPI needed.

Lets the Android client be exercised end to end before Tailscale/Slurm are
wired up. Serves the same contract as docs/API_CONTRACT.md and mutates its
in-memory state so drain / resume / reboot / wol / scancel visibly work.

    python3 tools/mock_gateway.py --port 8000 --token devtoken

Emulator points at  http://10.0.2.2:8000/   (host loopback)
Physical device at  http://<your-laptop-lan-ip>:8000/
"""
from __future__ import annotations

import argparse
import json
import random
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

LOCK = threading.Lock()
START = time.time()

NODES = {
    "login01": {"state": "IDLE", "total": 16, "mem": 65536, "temp": 38.0},
    "login02": {"state": "IDLE", "total": 16, "mem": 65536, "temp": 37.0},
    "node01": {"state": "ALLOCATED", "total": 32, "mem": 131072, "temp": 64.0},
    "node02": {"state": "MIXED", "total": 32, "mem": 131072, "temp": 58.0},
    "node03": {"state": "DRAIN", "total": 32, "mem": 131072, "temp": 41.0,
               "reason": "Kernel update pending"},
    "node04": {"state": "IDLE~", "total": 32, "mem": 131072, "temp": None},
}

JOBS = [
    {"job_id": 48217, "name": "md-solvate", "user": "ravi", "partition": "compute",
     "state": "RUNNING", "runtime": "02:14:31", "nodes": "node01"},
    {"job_id": 48218, "name": "cfd-sweep", "user": "ananya", "partition": "compute",
     "state": "RUNNING", "runtime": "00:41:02", "nodes": "node02"},
    {"job_id": 48219, "name": "bert-finetune", "user": "ravi", "partition": "gpu",
     "state": "PENDING", "runtime": "00:00:00", "nodes": None,
     "reason": "Resources"},
]

PORTS = [
    {"port": "1/0/1", "label": "mgmt01", "link_up": True, "speed_mbps": 1000,
     "expected_mbps": 1000, "media": "RJ45"},
    {"port": "1/0/2", "label": "login01", "link_up": True, "speed_mbps": 1000,
     "expected_mbps": 1000, "media": "RJ45"},
    {"port": "1/0/3", "label": "login02", "link_up": True, "speed_mbps": 1000,
     "expected_mbps": 1000, "media": "RJ45"},
    {"port": "1/0/49", "label": "node01", "link_up": True, "speed_mbps": 10000,
     "expected_mbps": 10000, "media": "SFP+"},
    {"port": "1/0/50", "label": "node02", "link_up": True, "speed_mbps": 1000,
     "expected_mbps": 10000, "media": "SFP+"},   # deliberate under-speed
    {"port": "1/0/51", "label": "node03", "link_up": True, "speed_mbps": 10000,
     "expected_mbps": 10000, "media": "SFP+"},
    {"port": "1/0/52", "label": "node04", "link_up": False, "speed_mbps": 0,
     "expected_mbps": 10000, "media": "SFP+"},   # powered off
]

SWITCH_REACHABLE = True


def jitter(base, spread):
    return round(max(0.0, base + random.uniform(-spread, spread)), 1)


def node_payload(name, cfg):
    state = cfg["state"]
    total = cfg["total"]
    if state.startswith("ALLOC"):
        alloc = total
    elif state.startswith("MIX"):
        alloc = total // 2
    else:
        alloc = 0
    idle = total - alloc
    offline = state.endswith("~") or state.startswith("DOWN")
    temp = cfg.get("temp")
    payload = {
        "name": name,
        "state": state,
        "partition": "compute" if name.startswith("node") else "login",
        "cpus": f"{alloc}/{idle}/0/{total}",
        "memory_mb": cfg["mem"],
        "load": 0.0 if offline else round(alloc * random.uniform(0.8, 1.05), 2),
        "reason": cfg.get("reason", ""),
        # Netdata telemetry is optional: node04 is off, so it reports nulls.
        "hw": {
            "temp_c": None if (offline or temp is None) else jitter(temp, 2.0),
            "cpu_pct": None if offline else jitter(alloc / total * 100 if total else 0, 6.0),
        },
    }
    return payload


def dashboard():
    with LOCK:
        return {
            "generated_at": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
            "head": {
                "name": "mgmt01",
                "cpu_pct": jitter(14.0, 6.0),
                "ram_pct": jitter(38.0, 4.0),
                "load_1m": round(random.uniform(0.2, 1.4), 2),
                "disk_root_pct": jitter(57.0, 0.4),
                "uptime": f"{int((time.time() - START) // 60)}m",
            },
            "nodes": [node_payload(n, c) for n, c in NODES.items()],
            "jobs": list(JOBS),
            "switch": {
                "reachable": SWITCH_REACHABLE,
                "model": "D-Link DGS-1250-52X",
                "host": "10.10.0.2",
                "error": None if SWITCH_REACHABLE else "SNMP timeout after 3 retries",
                "ports": PORTS,
            },
        }


NODE_ACTION = re.compile(r"^/api/v1/nodes/([A-Za-z0-9_.-]+)/(drain|resume|reboot|wol)$")
JOB_ACTION = re.compile(r"^/api/v1/jobs/([A-Za-z0-9_.-]+)$")


class Handler(BaseHTTPRequestHandler):
    server_version = "AegisMock/1.0"
    token = ""

    def log_message(self, fmt, *args):
        print(f"[mock] {self.address_string()} {fmt % args}")

    def _authorized(self):
        if not Handler.token:
            return True
        return self.headers.get("Authorization", "") == f"Bearer {Handler.token}"

    def _send(self, code, payload):
        body = json.dumps(payload).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _guard(self):
        if not self._authorized():
            self._send(401, {"detail": "Invalid or missing Bearer token"})
            return False
        return True

    def do_GET(self):
        if not self._guard():
            return
        if self.path.rstrip("/") == "/api/v1/dashboard":
            self._send(200, dashboard())
        else:
            self._send(404, {"detail": f"No route for {self.path}"})

    def do_POST(self):
        if not self._guard():
            return
        match = NODE_ACTION.match(self.path.rstrip("/"))
        if not match:
            self._send(404, {"detail": f"No route for {self.path}"})
            return
        name, action = match.group(1), match.group(2)
        if name not in NODES:
            self._send(404, {"detail": f"Unknown node {name}"})
            return

        length = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(length) if length else b""
        reason = ""
        if raw:
            try:
                reason = (json.loads(raw) or {}).get("reason", "")
            except json.JSONDecodeError:
                pass

        with LOCK:
            if action == "drain":
                NODES[name]["state"] = "DRAIN"
                NODES[name]["reason"] = reason or "Drained via API"
                msg = f"{name} set to DRAIN"
            elif action == "resume":
                NODES[name]["state"] = "IDLE"
                NODES[name]["reason"] = ""
                msg = f"{name} resumed"
            elif action == "reboot":
                NODES[name]["state"] = "DOWN*"
                NODES[name]["reason"] = "Rebooting"
                threading.Timer(12.0, _restore, args=(name,)).start()
                msg = f"Reboot issued for {name}"
            else:  # wol
                NODES[name]["state"] = "IDLE"
                NODES[name]["reason"] = ""
                NODES[name].setdefault("temp", 35.0)
                for port in PORTS:
                    if port["label"] == name:
                        port["link_up"] = True
                        port["speed_mbps"] = port["expected_mbps"]
                msg = f"Magic packet sent to {name}"
        self._send(200, {"ok": True, "message": msg, "node": name,
                         "state": NODES[name]["state"]})

    def do_DELETE(self):
        if not self._guard():
            return
        match = JOB_ACTION.match(self.path.rstrip("/"))
        if not match:
            self._send(404, {"detail": f"No route for {self.path}"})
            return
        job_id = match.group(1)
        with LOCK:
            before = len(JOBS)
            JOBS[:] = [j for j in JOBS if str(j["job_id"]) != job_id]
            if len(JOBS) == before:
                self._send(404, {"detail": f"Job {job_id} not in queue"})
                return
        self._send(200, {"ok": True, "message": f"scancel {job_id} accepted"})


def _restore(name):
    with LOCK:
        NODES[name]["state"] = "IDLE"
        NODES[name]["reason"] = ""


def main():
    parser = argparse.ArgumentParser(description="AEGIS mock mgmt01 gateway")
    parser.add_argument("--port", type=int, default=8000)
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--token", default="devtoken",
                        help="Bearer token the app must send; empty disables auth")
    args = parser.parse_args()

    Handler.token = args.token
    server = ThreadingHTTPServer((args.host, args.port), Handler)
    print(f"[mock] AEGIS gateway on http://{args.host}:{args.port}/api/v1/dashboard")
    print(f"[mock] Bearer token: {args.token or '(auth disabled)'}")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\n[mock] stopped")


if __name__ == "__main__":
    main()
