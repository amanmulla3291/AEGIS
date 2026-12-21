"""End-to-end test: real gateway process + fake Slurm/SNMP/SSH/Netdata.

    /path/to/venv/bin/python tests/e2e.py
"""
import json
import os
import re
import shutil
import signal
import socket
import subprocess
import sys
import threading
import time
import urllib.parse

import httpx

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
FAKEBIN = os.path.join(HERE, "fakebin")
WORK = "/tmp/aegis-e2e"
TOKEN = "e2e-" + "x" * 40
PORT = 18000
BASE = f"http://127.0.0.1:{PORT}"
AUTH = {"Authorization": f"Bearer {TOKEN}"}

failures = []


def check(cond, label):
    print(("  PASS " if cond else "  FAIL ") + label)
    if not cond:
        failures.append(label)


def setup():
    shutil.rmtree(WORK, ignore_errors=True)
    os.makedirs(WORK)
    with open(f"{WORK}/token", "w") as fh:
        fh.write(TOKEN + "\n")
    with open(f"{WORK}/action-nodes", "w") as fh:
        fh.write("login01\nlogin02\nnode01\nnode02\nnode03\nnode04\n")
    with open(f"{WORK}/action.conf", "w") as fh:
        fh.write(f"SLURM_BIN={FAKEBIN}\nREBOOT_METHOD=ssh\nPATH_MAP=/projects:{WORK}/srv/projects\n")
    files = {
        "home/ravi/md/slurm-48100.out": "step 1 ok\nstep 2 ok\nDone.\n",
        "srv/projects/ananya/cfd-48150.log": "iter 1 residual 1e-3\n",
        "srv/projects/ananya/cfd-48150.err": "Traceback: mesh not found\n",
        "home/ravi/scan/scan-48160_002.out": "x" * 5000 + "TAIL",
    }
    for rel, text in files.items():
        os.makedirs(os.path.dirname(f"{WORK}/{rel}"), exist_ok=True)
        with open(f"{WORK}/{rel}", "w") as fh:
            fh.write(text)
    wrapper = open(os.path.join(ROOT, "system/aegis-action")).read()
    wrapper = wrapper.replace('CONF_FILE="/etc/aegis/action.conf"', f'CONF_FILE="{WORK}/action.conf"')
    wrapper = wrapper.replace('ALLOW_FILE="/etc/aegis/action-nodes"', f'ALLOW_FILE="{WORK}/action-nodes"')
    with open(f"{WORK}/aegis-action", "w") as fh:
        fh.write(wrapper)
    os.chmod(f"{WORK}/aegis-action", 0o755)
    cfg = f"""
listen: {{host: 127.0.0.1, port: {PORT}}}
token_file: {WORK}/token
head_name: mgmt01
probe_port: 29999
nodes:
  login01: {{partition: login, address: 127.0.0.1}}
  login02: {{partition: login, address: 127.0.0.3}}
  node01:  {{mac: "aa:bb:cc:dd:ee:01"}}
  node02:  {{}}
  node03:  {{address: 127.0.0.1}}
  node04:  {{address: 127.0.0.2, mac: "aa-bb-cc-dd-ee-04"}}
actions: {{command: ["{WORK}/aegis-action"], timeout_s: 10}}
netdata: {{url: "http://127.0.0.1:29999", mode: auto, direct_port: 29998, timeout_s: 1}}
wol: {{broadcast: 127.0.0.1, port: 40009}}
switch:
  enabled: true
  host: 10.10.0.2
  community: public
  cache_s: 0.3
  ports:
    - {{port: "1/0/1",  if_index: 1,  label: mgmt01,  expected_mbps: 1000,  media: RJ45}}
    - {{port: "1/0/49", if_index: 49, label: node01,  expected_mbps: 10000, media: SFP+}}
    - {{port: "1/0/50", if_index: 50, label: node02,  expected_mbps: 10000, media: SFP+}}
    - {{port: "1/0/52", if_index: 52, label: node04,  expected_mbps: 10000, media: SFP+}}
alerts: {{temp_warn_c: 70, temp_crit_c: 90, failed_jobs_hours: 2000}}
health:
  services: [slurmctld, slurmdbd, munge]
  backup_unit: borg-backup.service
  disk_paths: ["/"]
audit_file: {WORK}/audit.jsonl
cache_s: 0.2
log_level: info
"""
    with open(f"{WORK}/config.yaml", "w") as fh:
        fh.write(cfg)
    env = dict(os.environ,
               PATH=f"{FAKEBIN}:{os.environ['PATH']}",
               AEGIS_FAKE_STATE=f"{WORK}/state.json",
               AEGIS_FAKE_LOG=f"{WORK}/actions.log",
               AEGIS_FAKE_SNMP_DOWN=f"{WORK}/snmp-down",
               AEGIS_FAKE_WORK=WORK)
    return env


def wait_http(url, timeout=15):
    end = time.time() + timeout
    while time.time() < end:
        try:
            if httpx.get(url, timeout=1).status_code < 500:
                return True
        except httpx.HTTPError:
            time.sleep(0.2)
    return False


def kotlin_contract_check(dash):
    """Every field the app declares must decode: right JSON type, ints where Kotlin has Int/Long."""
    kt = os.environ.get("AEGIS_APP_MODELS", os.path.join(
        ROOT, "..", "app/src/main/java/com/aegis/bastion/model/ClusterModels.kt"))
    if not os.path.exists(kt):
        print("  SKIP Kotlin contract check (set AEGIS_APP_MODELS to the app's ClusterModels.kt)")
        return []
    src = open(kt).read()

    def fields(cls):
        body = src[src.index(f"data class {cls}("):]
        body = body[:body.index(")\n")]
        out = {}
        for m in re.finditer(r'(?:@SerialName\("([^"]+)"\)\s*)?(?:@Serializable\(with = \w+::class\)\s*)?val (\w+): ([\w<>?]+)', body):
            out[m.group(1) or m.group(2)] = m.group(3)
        return out

    def ok(value, ktype):
        nullable = ktype.endswith("?")
        base = ktype.rstrip("?")
        if value is None:
            return nullable
        if base in ("Int", "Long"):
            return isinstance(value, int) and not isinstance(value, bool)
        if base == "Double":
            return isinstance(value, (int, float)) and not isinstance(value, bool)
        if base == "Boolean":
            return isinstance(value, bool)
        if base == "String":
            return isinstance(value, (str, int))   # ids use LenientIdSerializer
        return True

    problems = []

    def verify(obj, cls, where):
        for key, ktype in fields(cls).items():
            if key in obj and not ok(obj[key], ktype):
                problems.append(f"{where}.{key}={obj[key]!r} vs {ktype}")
            if key not in obj and not ktype.endswith("?") and cls in ("ComputeNode", "SlurmJob", "SwitchPort") \
                    and key in ("name", "job_id", "port"):
                problems.append(f"{where}.{key} missing (required)")

    verify(dash["head"], "HeadNode", "head")
    for n in dash["nodes"]:
        verify(n, "ComputeNode", n["name"])
        verify(n["hw"], "NodeHardware", n["name"] + ".hw")
    for j in dash["jobs"]:
        verify(j, "SlurmJob", "job " + str(j["job_id"]))
    verify(dash["switch"], "SwitchFabric", "switch")
    for p in dash["switch"]["ports"]:
        verify(p, "SwitchPort", "port " + p["port"])
    return problems


def main():
    env = setup()
    procs = []
    wol_packets = []

    def udp_listener():
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.bind(("127.0.0.1", 40009))
        s.settimeout(30)
        try:
            while True:
                data, _ = s.recvfrom(4096)
                wol_packets.append(data)
        except OSError:
            pass
    threading.Thread(target=udp_listener, daemon=True).start()

    try:
        procs.append(subprocess.Popen([sys.executable, os.path.join(HERE, "fake_netdata.py")],
                                      stdout=subprocess.DEVNULL))
        gw_log = open(f"{WORK}/gateway.log", "w")
        procs.append(subprocess.Popen([sys.executable, "-m", "aegis_gateway", "--config", f"{WORK}/config.yaml"],
                                      cwd=ROOT, env=env, stdout=gw_log, stderr=subprocess.STDOUT))
        assert wait_http(f"{BASE}/healthz"), "gateway did not start"
        c = httpx.Client(base_url=BASE, timeout=8)

        print("\n[auth]")
        check(c.get("/healthz").status_code == 200, "healthz open")
        check(c.get("/api/v1/dashboard").status_code == 401, "no token -> 401")
        check(c.get("/api/v1/dashboard", headers={"Authorization": "Bearer nope"}).status_code == 401,
              "wrong token -> 401")
        check(c.get("/docs").status_code == 404 and c.get("/openapi.json").status_code == 404,
              "docs/openapi disabled")

        print("\n[dashboard]")
        t0 = time.time()
        r = c.get("/api/v1/dashboard", headers=AUTH)
        took = time.time() - t0
        check(r.status_code == 200, f"200 OK in {took:.2f}s")
        check(took < 4.5, "inside the app's 5s read timeout")
        d = r.json()
        json.dump(d, open(f"{WORK}/dashboard.json", "w"), indent=2)
        h = d["head"]
        check(h["name"] == "mgmt01" and all(isinstance(h[k], (int, float)) for k in
              ("cpu_pct", "ram_pct", "load_1m", "disk_root_pct")), "head metrics numeric")
        names = [n["name"] for n in d["nodes"]]
        check(names == ["login01", "login02", "node01", "node02", "node03", "node04"], f"node order {names}")
        N = {n["name"]: n for n in d["nodes"]}
        n1 = N["node01"]
        check(n1["state"] == "ALLOCATED" and n1["cpus_alloc"] == 32 and n1["cpus_total"] == 32, "node01 sinfo")
        check(n1["partition"] == "compute,debug", f"node01 partitions merged: {n1['partition']}")
        check(n1["hw"] == {"temp_c": 71.4, "cpu_pct": 91.5}, f"node01 parent telemetry {n1['hw']}")
        check(n1["telemetry_source"] == "parent", "node01 via parent")
        check(N["node02"]["hw"]["temp_c"] == 63.0 and N["node02"]["telemetry_source"] == "parent",
              "node02 matched FQDN child name")
        n3 = N["node03"]
        check(n3["hw"] == {"temp_c": 44.0, "cpu_pct": 8.5} and n3["telemetry_source"] == "direct",
              f"node03 direct via v3 fallback {n3['hw']}")
        check(n3["reason"] == "Kernel update pending" and n3["state"] == "DRAINED", "node03 reason/state")
        n4 = N["node04"]
        check(n4["hw"] == {"temp_c": None, "cpu_pct": None} and n4["load"] is None, "node04 offline -> nulls")
        check(n4["state"] == "IDLE~", "node04 powered-down marker kept")
        l1, l2 = N["login01"], N["login02"]
        check(l1["state"] == "ONLINE" and l1["partition"] == "login", "login01 ONLINE via probe")
        check(l1["load"] == 1.25 and l1["memory_mb"] == 65536, "login01 load/mem from Netdata")
        check(l2["state"] == "DOWN", "login02 DOWN when unreachable")
        jobs = {j["job_id"]: j for j in d["jobs"]}
        check(set(jobs) == {"48217", "48218", "48219_[1-4]"}, f"jobs {sorted(jobs)}")
        check(jobs["48218"]["name"] == "cfd|sweep", "pipe in job name survives")
        check(jobs["48219_[1-4]"]["nodes"] is None and jobs["48219_[1-4]"]["reason"] == "Resources",
              "pending job: no nodes, reason kept")
        check(jobs["48217"]["reason"] == "" and jobs["48217"]["node_count"] == 1, "running job fields")
        sw = d["switch"]
        P = {p["port"]: p for p in sw["ports"]}
        check(sw["reachable"] is True and sw["error"] is None, "switch reachable")
        check(P["1/0/50"]["link_up"] is True and P["1/0/50"]["speed_mbps"] == 1000
              and P["1/0/50"]["expected_mbps"] == 10000, "1/0/50 negotiated 1G on 10G port")
        check(P["1/0/52"]["link_up"] is False and P["1/0/52"]["speed_mbps"] == 0, "1/0/52 down")
        problems = kotlin_contract_check(d)
        check(not problems, "matches the app's Kotlin models" + (f": {problems}" if problems else ""))


        print("\n[alerts]")
        r = c.get("/api/v1/alerts", headers=AUTH)
        check(r.status_code == 200, f"alerts 200 ({r.status_code} {r.text[:160]})")
        A = r.json()
        ids = {a["id"]: a for a in A["alerts"]}
        want = {
            "node-down:login02": "critical",          # TCP probe fails
            "port-down:1/0/52": "critical",
            "netdata:node01:disk_space_usage": "critical",
            "node-drain:node03": "warning",
            "temp:node01": "warning",                 # 71.4 >= 70
            "port-slow:1/0/50": "warning",            # 1G on a 10G port
            "netdata:mgmt01:ram_in_use": "warning",   # parent's own alarm
            "health:service:slurmdbd": "warning",
            "job:48150": "info",
            "job:48180": "info",
        }
        missing = {k: v for k, v in want.items() if ids.get(k, {}).get("severity") != v}
        check(not missing, f"expected alerts with severities (missing/wrong: {missing})")
        check("netdata:node01:cpu_usage" not in ids, "CLEAR Netdata alarms ignored")
        check("health:slurm:nodes" not in ids and "health:switch:snmp" not in ids,
              "no duplicate health alerts for things reported directly")
        check(not any(k.startswith("job:4816") or k == "job:48100" for k in ids),
              "cancelled/completed jobs are not alerts")
        sev = [a["severity"] for a in A["alerts"]]
        check(sev == sorted(sev, key={"critical": 0, "warning": 1, "info": 2}.get), "critical first")
        check(A["counts"]["critical"] == sum(1 for a in A["alerts"] if a["severity"] == "critical"), "counts")
        time.sleep(1.1)
        A2 = {a["id"]: a for a in c.get("/api/v1/alerts", headers=AUTH).json()["alerts"]}
        check(all(A2[k]["since"] == ids[k]["since"] for k in want if k in A2), "since is stable across polls")

        print("\n[health]")
        r = c.get("/api/v1/health", headers=AUTH)
        Hc = {x["id"]: x for x in r.json()["checks"]}
        check(r.status_code == 200 and r.json()["ok"] is False and r.json()["failing"] >= 1,
              f"health reports failures ({r.json().get('failing')})")
        check(Hc["service:slurmctld"]["ok"] is True and Hc["service:slurmdbd"]["ok"] is False
              and Hc["service:slurmdbd"]["detail"] == "inactive", "systemd services")
        check(Hc["time:chrony"]["ok"] is True and "192.168.2.1" in Hc["time:chrony"]["detail"], "chrony")
        check(Hc["nfs:exports"]["ok"] is True and "/srv/projects" in Hc["nfs:exports"]["detail"], "NFS exports")
        check(Hc["backup"]["ok"] is True and "h ago" in Hc["backup"]["detail"], "backup ran recently")
        check(Hc["disk:/"]["ok"] in (True, False) and "GiB free" in Hc["disk:/"]["detail"], "disk usage")
        check(Hc["slurm:nodes"]["ok"] is True and Hc["switch:snmp"]["ok"] is True, "slurm + switch summary")
        check(Hc["netdata:children"]["ok"] is False and "node03" in Hc["netdata:children"]["detail"],
              "Netdata children not streaming are named")

        print("\n[node detail]")
        r = c.get("/api/v1/nodes/node01/detail?minutes=30", headers=AUTH)
        N = r.json()
        S = N.get("series", {})
        check(r.status_code == 200 and N["telemetry"] is True, f"node01 detail ({r.status_code} {r.text[:120]})")
        check(len(S["cpu_pct"]) == 120 and S["cpu_pct"][0][0] < S["cpu_pct"][-1][0], "120 points, oldest first")
        check(abs(S["cpu_pct"][0][1] - 91.5) < 0.01, f"cpu = non-idle sum ({S['cpu_pct'][0][1]})")
        check(abs(S["ram_pct"][0][1] - 100 * 20000 / 65536) < 0.01, f"ram % of total ({S['ram_pct'][0][1]})")
        check(S["temp_c"] and abs(S["temp_c"][0][1] - 71.4) < 0.01, "temperature series from CPU package chart")
        check(S["net_in_kbps"][0][1] == 1200.0 and S["net_out_kbps"][0][1] == 800.0, "net in/out (abs)")
        sm = {x["context"]: x for x in N["smart"]}
        check(sm.get("smartctl.device_smart_status", {}).get("values") == {"passed": 1, "failed": 0}
              and sm.get("smartctl.device_temperature", {}).get("values") == {"temperature": 41},
              "SMART status and disk temperature")
        check([a["name"] for a in N["alarms"]] == ["disk_space_usage"], "node01's raised alarms only")
        r = c.get("/api/v1/nodes/node04/detail", headers=AUTH).json()
        check(r["telemetry"] is False and r["series"] == {} and r["smart"] == [], "no Netdata -> telemetry false")
        check(c.get("/api/v1/nodes/node99/detail", headers=AUTH).status_code == 404, "unknown node -> 404")
        check(c.get("/api/v1/nodes/node01/detail?minutes=99999", headers=AUTH).status_code == 422, "range capped")

        print("\n[switch counters]")
        r1 = c.get("/api/v1/switch/counters", headers=AUTH).json()
        check(r1["reachable"] is True and len(r1["ports"]) == 4 and r1["ports"][0]["in_mbps"] is None,
              "first read: totals, no rates yet")
        time.sleep(1.2)
        r2 = c.get("/api/v1/switch/counters", headers=AUTH).json()
        C2 = {p["port"]: p for p in r2["ports"]}
        check(95 < (C2["1/0/1"]["in_mbps"] or 0) < 105 and 45 < (C2["1/0/1"]["out_mbps"] or 0) < 51,
              f"rates ~100/48 Mb/s ({C2['1/0/1']['in_mbps']}, {C2['1/0/1']['out_mbps']})")
        check(C2["1/0/50"]["new_errors"] >= 1 and C2["1/0/1"]["new_errors"] == 0, "new errors per port")

        print("\n[actions]")
        r = c.post("/api/v1/nodes/node02/drain", headers=AUTH,
                   json={"reason": 'Fan noise"; rm -rf / $(id) `x`'})
        check(r.status_code == 200 and r.json()["ok"] is True, f"drain node02 -> {r.status_code} {r.text[:80]}")
        log = open(f"{WORK}/actions.log").read()
        check("Reason=Fan noise; rm -rf / (id) x'" in log and "$" not in log and "`" not in log,
              "quotes, $ and backticks stripped before scontrol")
        d = c.get("/api/v1/dashboard", headers=AUTH).json()
        n2 = [n for n in d["nodes"] if n["name"] == "node02"][0]
        check(n2["state"] == "DRAINING", f"next poll shows {n2['state']} (cache invalidated)")
        r = c.post("/api/v1/nodes/node02/resume", headers=AUTH)
        d = c.get("/api/v1/dashboard", headers=AUTH).json()
        n2 = [n for n in d["nodes"] if n["name"] == "node02"][0]
        check(r.status_code == 200 and n2["state"] == "IDLE", "resume node02 -> IDLE")
        r = c.post("/api/v1/nodes/node01/reboot", headers=AUTH)
        log = open(f"{WORK}/actions.log").read()
        check(r.status_code == 200 and "root@node01" in log and "systemctl --no-block reboot" in log,
              "reboot node01 via ssh")
        check(c.post("/api/v1/nodes/node99/drain", headers=AUTH, json={}).status_code == 404,
              "unknown node -> 404")
        r = c.post("/api/v1/nodes/login02/drain", headers=AUTH, json={"reason": "x"})
        check(r.status_code == 502 and "Invalid node name" in r.json()["detail"],
              f"non-Slurm node drain -> 502 with scontrol's error")
        check(c.post("/api/v1/nodes/node03/drain", headers=AUTH).status_code == 200,
              "drain with no body uses default reason")

        print("\n[wake-on-lan]")
        r = c.post("/api/v1/nodes/node01/wol", headers=AUTH)
        time.sleep(0.3)
        expect = b"\xff" * 6 + bytes.fromhex("aabbccddee01") * 16
        check(r.status_code == 200 and len(wol_packets) == 3 and all(p == expect for p in wol_packets),
              f"3 valid magic packets for node01 ({len(wol_packets)} received)")
        wol_packets.clear()
        c.post("/api/v1/nodes/node04/wol", headers=AUTH)
        time.sleep(0.3)
        check(wol_packets and wol_packets[0][6:12] == bytes.fromhex("aabbccddee04"), "dash-separated MAC ok")
        r = c.post("/api/v1/nodes/node02/wol", headers=AUTH)
        check(r.status_code == 409 and "No MAC" in r.json()["detail"], "no MAC -> 409")

        print("\n[cancel]")
        check(c.delete("/api/v1/jobs/48218", headers=AUTH).status_code == 200, "cancel 48218")
        arr = urllib.parse.quote("48219_[1-4]", safe="")
        check(c.delete(f"/api/v1/jobs/{arr}", headers=AUTH).status_code == 200, "cancel array 48219_[1-4]")
        jobs = [j["job_id"] for j in c.get("/api/v1/dashboard", headers=AUTH).json()["jobs"]]
        check(jobs == ["48217"], f"queue now {jobs}")
        check(c.delete("/api/v1/jobs/1%3Bid", headers=AUTH).status_code == 400, "injection job id -> 400")
        r = c.delete("/api/v1/jobs/99999", headers=AUTH)
        check(r.status_code == 502 and "Invalid job id" in r.json()["detail"], "unknown job -> 502 with detail")


        print("\n[job history]")
        r = c.get("/api/v1/jobs/history", headers=AUTH)
        check(r.status_code == 200, f"history 200 ({r.status_code} {r.text[:120]})")
        H = r.json()
        ids = [j["job_id"] for j in H["jobs"]]
        check(ids == ["48180", "48170", "48160_2", "48150", "48100"], f"newest first, no steps: {ids}")
        J = {j["job_id"]: j for j in H["jobs"]}
        check(J["48100"]["name"] == "md|equil" and J["48100"]["node_count"] == 2 and J["48100"]["cpus"] == 16,
              "pipe in name survives, counts are ints")
        c2 = J["48160_2"]
        check(c2["state"] == "CANCELLED" and c2["state_detail"] == "by 1001" and c2["exit_signal"] == 15,
              "'CANCELLED by 1001' split, signal 15")
        check(J["48150"]["state"] == "FAILED" and J["48150"]["exit_status"] == 1, "failed job exit status 1")
        check([j["job_id"] for j in c.get("/api/v1/jobs/history?state=failed", headers=AUTH).json()["jobs"]]
              == ["48150"], "state filter")
        check(len(c.get("/api/v1/jobs/history?user=ravi", headers=AUTH).json()["jobs"]) == 3, "user filter")
        r = c.get("/api/v1/jobs/history?limit=2", headers=AUTH).json()
        check(len(r["jobs"]) == 2 and r["truncated"] is True, "limit + truncated flag")
        check(c.get("/api/v1/jobs/history?state=BOGUS", headers=AUTH).status_code == 400, "bad state -> 400")
        check(c.get("/api/v1/jobs/history?user=a%3Bid", headers=AUTH).status_code == 400, "bad user -> 400")
        check(c.get("/api/v1/jobs/history?days=0", headers=AUTH).status_code == 422, "days out of range -> 422")
        check(c.get("/api/v1/jobs/history").status_code == 401, "history needs the token")

        print("\n[job detail]")
        r = c.get("/api/v1/jobs/48100", headers=AUTH)
        D = r.json()
        check(r.status_code == 200 and [s["step"] for s in D["steps"]] == ["batch", "0"],
              f"detail with steps {r.status_code}")
        check(D["max_rss_mb"] == 2560.0 and D["steps"][0]["max_rss_mb"] == 1791.5,
              f"peak memory from steps ({D['max_rss_mb']}, {D['steps'][0]['max_rss_mb']})")
        check(D["work_dir"].endswith("/home/ravi/md") and D["time_limit"] == "04:00:00"
              and D["total_cpu"] == "23:10:00", "work dir, time limit, CPU time")
        check(c.get("/api/v1/jobs/99999", headers=AUTH).status_code == 404, "unknown job -> 404")
        check(c.get("/api/v1/jobs/48100%3Bid", headers=AUTH).status_code == 400, "injection id -> 400")
        check(c.get("/api/v1/jobs/48219_%5B1-4%5D", headers=AUTH).status_code == 400, "array range -> 400")

        print("\n[job output]")
        open(f"{WORK}/actions.log", "w").close()
        r = c.get("/api/v1/jobs/48100/output", headers=AUTH)
        O = r.json()
        check(r.status_code == 200 and O["text"] == "step 1 ok\nstep 2 ok\nDone.\n"
              and O["path"].endswith("/home/ravi/md/slurm-48100.out") and O["truncated"] is False,
              f"default slurm-%j.out in WorkDir ({r.status_code} {r.text[:100]})")
        check("runuser ravi" in open(f"{WORK}/actions.log").read(), "read as the job owner, not root")
        O = c.get("/api/v1/jobs/48150/output?stream=out", headers=AUTH).json()
        check(O.get("path", "").endswith("/srv/projects/ananya/cfd-48150.log") and "residual" in O["text"],
              "PATH_MAP rewrites /projects to mgmt01's path")
        O = c.get("/api/v1/jobs/48150/output?stream=err", headers=AUTH).json()
        check("mesh not found" in O.get("text", ""), "separate stderr file")
        O = c.get("/api/v1/jobs/48160_2/output", headers=AUTH).json()
        check(O.get("path", "").endswith("/scan/scan-48160_002.out"), f"%x-%A_%3a expanded: {O.get('path')}")
        O = c.get("/api/v1/jobs/48160_2/output?max_kb=1", headers=AUTH).json()
        check(O["truncated"] is True and len(O["text"]) == 1024 and O["text"].endswith("TAIL")
              and O["size"] == 5004, "max_kb keeps the tail, flags truncation")
        r = c.get("/api/v1/jobs/48170/output", headers=AUTH)
        check(r.status_code == 502 and "system account" in r.json()["detail"],
              "root-owned job (--output=/etc/shadow) refused")
        r = c.get("/api/v1/jobs/48180/output", headers=AUTH)
        check(r.status_code == 502 and "cannot read" in r.json()["detail"], "node-local file -> clear 502")
        check(c.get("/api/v1/jobs/48100/output?stream=log", headers=AUTH).status_code == 400, "bad stream -> 400")
        check(c.get("/api/v1/jobs/48100/output?max_kb=5000", headers=AUTH).status_code == 422, "max_kb capped")

        print("\n[partial failures]")
        open(f"{WORK}/snmp-down", "w").close()
        time.sleep(0.5)
        sw = c.get("/api/v1/dashboard", headers=AUTH).json()["switch"]
        check(sw["reachable"] is False and "Timeout" in (sw["error"] or ""), f"switch down: {sw['error']}")
        check(len(sw["ports"]) == 4 and sw["ports"][1]["link_up"] is True, "last good ports kept for the banner")
        os.remove(f"{WORK}/snmp-down")

        print("\n[concurrency]")
        import concurrent.futures as cf
        with cf.ThreadPoolExecutor(12) as ex:
            codes = list(ex.map(lambda _: httpx.get(f"{BASE}/api/v1/dashboard", headers=AUTH, timeout=8).status_code,
                                range(24)))
        check(all(x == 200 for x in codes), "24 parallel polls all 200")

        print("\n[audit log]")
        E = c.get("/api/v1/audit", headers=AUTH).json()["entries"]
        acts = [(e["action"], e["target"], e["ok"]) for e in E]
        check(("drain", "node02", True) in acts and ("reboot", "node01", True) in acts
              and ("wol", "node01", True) in acts and ("cancel", "48218", True) in acts,
              "audit has drain/reboot/wol/cancel")
        check(("drain", "login02", False) in acts and ("output", "48170 out", False) in acts,
              "failures are audited too")
        check(E[0]["ts"] >= E[-1]["ts"], "newest first")
        dr = [e for e in E if e["action"] == "drain" and e["target"] == "node02"][0]
        check(dr["detail"].startswith("Fan noise") and dr["who"], "drain reason and caller recorded")
        only = c.get("/api/v1/audit?action=wol&limit=1", headers=AUTH).json()["entries"]
        check(len(only) == 1 and only[0]["action"] == "wol", "filter + limit")
        check(c.get("/api/v1/audit?action=x;y", headers=AUTH).status_code == 400, "bad filter -> 400")
        check(TOKEN not in open(f"{WORK}/audit.jsonl").read(), "token never in audit file")
        glog = open(f"{WORK}/gateway.log").read()
        check("action drain node02" in glog and "rejected request" in glog, "actions and rejections logged")
        check(TOKEN not in glog, "token never logged")
    finally:
        for p in procs:
            p.send_signal(signal.SIGTERM)
        for p in procs:
            try:
                p.wait(5)
            except subprocess.TimeoutExpired:
                p.kill()

    print("\n[--once with Slurm broken]")
    bad = open(f"{WORK}/config.yaml").read().replace('netdata: {url: "http://127.0.0.1:29999"',
                                                      'slurm: {bin_dir: /nonexistent}\nnetdata: {url: "http://127.0.0.1:29999"')
    open(f"{WORK}/config-bad.yaml", "w").write(bad)
    out = subprocess.run([sys.executable, "-m", "aegis_gateway", "--config", f"{WORK}/config-bad.yaml", "--once"],
                         cwd=ROOT, env=env, capture_output=True, text=True, timeout=30)
    d = json.loads(out.stdout)
    st = {n["name"]: n for n in d["nodes"]}
    check(st["node01"]["state"] == "UNKNOWN" and "Slurm unavailable" in st["node01"]["reason"],
          "sinfo missing -> UNKNOWN + reason, screen still renders")
    check(d["jobs"] == [] and d["head"]["cpu_pct"] is not None, "jobs empty, head still reported")
    summ = subprocess.run([sys.executable, "-m", "aegis_gateway.summary"], input=out.stdout,
                          cwd=ROOT, capture_output=True, text=True)
    check(summ.returncode == 0 and "node01" in summ.stdout, "aegisctl summary renders")

    print("\n[wrapper validation]")
    w = f"{WORK}/aegis-action"
    for args, want in ((["drain", "node01;id"], "invalid node name"),
                       (["drain", "mgmt01"], "not listed"),
                       (["cancel", "1;id"], "invalid job id"),
                       (["cancel", "$(id)"], "invalid job id"),
                       (["format", "node01"], "usage"),
                       (["output", "48100;id", "out", "4096"], "invalid job id"),
                       (["output", "48100", "../x", "4096"], "stream must be"),
                       (["output", "48100", "out", "99999999"], "invalid size"),
                       (["output", "48100", "out", "10"], "invalid size")):
        p = subprocess.run([w, *args], capture_output=True, text=True, env=env)
        check(p.returncode == 2 and want in p.stderr, f"wrapper rejects {args}")
    with open(f"{WORK}/action.conf", "w") as fh:
        fh.write(f"SLURM_BIN={FAKEBIN}\nREBOOT_METHOD=$(touch /tmp/pwned)\n")
    subprocess.run([w, "reboot", "node01"], capture_output=True, env=env)
    check(not os.path.exists("/tmp/pwned"), "action.conf is parsed, never executed")

    print(f"\n{'ALL PASSED' if not failures else f'{len(failures)} FAILED'}")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
