"""Active problems for GET /api/v1/alerts, which the app polls in the background.

Every alert has a stable `id` (e.g. "node-down:node02") so the phone can notify
only about ids it has not seen yet, and `since` (when the gateway first saw it).
"""
import time
from typing import Dict, List, Optional

SEVERITY_ORDER = {"critical": 0, "warning": 1, "info": 2}
FAILED_STATES = ("FAILED", "TIMEOUT", "OUT_OF_MEMORY", "NODE_FAIL")


def alert(aid: str, severity: str, kind: str, title: str, detail: str = "",
          target: Optional[str] = None) -> dict:
    return {"id": aid, "severity": severity, "kind": kind, "title": title,
            "detail": detail, "target": target}


def node_alerts(cfg, nodes: List[dict]) -> List[dict]:
    out = []
    for n in nodes:
        name = n.get("name", "?")
        state = str(n.get("state") or "").upper()
        reason = n.get("reason") or ""
        if state == "DOWN" or any(t in state for t in ("DOWN", "NOT_RESPONDING", "FAIL")) or state.endswith("*"):
            out.append(alert(f"node-down:{name}", "critical", "node", f"{name} is {state.lower() or 'down'}",
                             reason, name))
        elif "DRAIN" in state:
            out.append(alert(f"node-drain:{name}", "warning", "node", f"{name} is {state.lower()}",
                             reason, name))
        temp = (n.get("hw") or {}).get("temp_c")
        if isinstance(temp, (int, float)):
            if temp >= cfg.alert_temp_crit_c:
                out.append(alert(f"temp:{name}", "critical", "temperature", f"{name} CPU at {temp:.0f} °C",
                                 f"critical threshold {cfg.alert_temp_crit_c:.0f} °C", name))
            elif temp >= cfg.alert_temp_warn_c:
                out.append(alert(f"temp:{name}", "warning", "temperature", f"{name} CPU at {temp:.0f} °C",
                                 f"warning threshold {cfg.alert_temp_warn_c:.0f} °C", name))
    return out


def switch_alerts(sw: Optional[dict]) -> List[dict]:
    if sw is None:
        return []
    if not sw.get("reachable"):
        return [alert("switch-unreachable", "warning", "switch", "Switch not answering SNMP",
                      sw.get("error") or "", sw.get("host"))]
    out = []
    for p in sw.get("ports") or []:
        who = f"{p['port']}" + (f" ({p['label']})" if p.get("label") else "")
        if p.get("link_up") is False:
            out.append(alert(f"port-down:{p['port']}", "critical", "switch", f"Switch port {who} link down",
                             "", p.get("label")))
        elif p.get("link_up") and p.get("expected_mbps") and p.get("speed_mbps") \
                and p["speed_mbps"] < p["expected_mbps"]:
            out.append(alert(f"port-slow:{p['port']}", "warning", "switch",
                             f"Switch port {who} at {p['speed_mbps']} Mb/s",
                             f"expected {p['expected_mbps']} Mb/s - check cable/SFP", p.get("label")))
    return out


def netdata_alerts(alarms: List[dict]) -> List[dict]:
    return [alert(f"netdata:{a['host']}:{a['name']}", "critical" if a["status"] == "CRITICAL" else "warning",
                  "netdata", f"{a['host']}: {a['summary']}",
                  " ".join(x for x in (a.get("value"), a.get("chart")) if x), a["host"])
            for a in alarms]


def job_alerts(failed_jobs: List[dict]) -> List[dict]:
    return [alert(f"job:{j['job_id']}", "info", "job",
                  f"Job {j['job_id']} {j.get('name') or ''} {j['state'].lower()}".replace("  ", " "),
                  " · ".join(x for x in (j.get("user"), j.get("nodes"), j.get("exit_code") and f"exit {j['exit_code']}",
                                         j.get("end")) if x), j["job_id"])
            for j in failed_jobs if j.get("state") in FAILED_STATES]


# Already raised by node_alerts/switch_alerts with more detail.
_COVERED_ELSEWHERE = {"slurm:nodes", "switch:snmp"}


def health_alerts(checks: List[dict]) -> List[dict]:
    return [alert(f"health:{c['id']}", "warning", "health", f"{c['label']}: problem", c.get("detail") or "")
            for c in checks if c.get("ok") is False and c["id"] not in _COVERED_ELSEWHERE]


class AlertTracker:
    """Remembers when each alert id was first seen, so `since` survives polls."""

    def __init__(self):
        self.first_seen: Dict[str, float] = {}

    def stamp(self, alerts: List[dict]) -> List[dict]:
        now = time.time()
        current = {a["id"] for a in alerts}
        for aid in list(self.first_seen):
            if aid not in current:
                del self.first_seen[aid]
        for a in alerts:
            t = self.first_seen.setdefault(a["id"], now)
            a["since"] = time.strftime("%Y-%m-%dT%H:%M:%S%z", time.localtime(t))
        # Same id twice (e.g. two failing checks map to one) -> keep the more severe.
        best: Dict[str, dict] = {}
        for a in alerts:
            old = best.get(a["id"])
            if old is None or SEVERITY_ORDER[a["severity"]] < SEVERITY_ORDER[old["severity"]]:
                best[a["id"]] = a
        return sorted(best.values(), key=lambda a: (SEVERITY_ORDER[a["severity"]], a["since"], a["id"]))
