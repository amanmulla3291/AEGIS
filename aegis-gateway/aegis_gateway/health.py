"""Cluster health checks for GET /api/v1/health, all unprivileged on mgmt01.

Each check is {"id", "group", "label", "ok", "detail"} where ok is True, False,
or None (could not tell, e.g. the tool is missing).
"""
import asyncio
import re
import time
from typing import List, Optional

import psutil

from .config import Config
from .proc import run


def check(cid: str, group: str, label: str, ok: Optional[bool], detail: str = "") -> dict:
    return {"id": cid, "group": group, "label": label, "ok": ok, "detail": detail}


async def _service(name: str) -> dict:
    rc, out, err = await run(["systemctl", "is-active", name], 3.0)
    state = (out.strip() or err.strip() or f"exit {rc}").splitlines()[0]
    if rc == 127:
        return check(f"service:{name}", "services", name, None, "systemctl not found")
    return check(f"service:{name}", "services", name, state == "active", state)


async def _chrony() -> dict:
    rc, out, err = await run(["chronyc", "-n", "tracking"], 3.0)
    if rc != 0:
        return check("time:chrony", "time", "Clock sync (chrony)", None if rc == 127 else False,
                     (err.strip() or out.strip() or f"exit {rc}")[:160])
    leap = re.search(r"Leap status\s*:\s*(.+)", out)
    offset = re.search(r"System time\s*:\s*([0-9.]+) seconds (fast|slow)", out)
    ref = re.search(r"Reference ID\s*:\s*\S+\s*\(([^)]*)\)", out)
    leap_s = leap.group(1).strip() if leap else "?"
    off = float(offset.group(1)) if offset else None
    ok = leap_s == "Normal" and (off is None or off < 0.5)
    detail = f"leap {leap_s}"
    if off is not None:
        detail += f", offset {off * 1000:.1f} ms {offset.group(2)}"
    if ref:
        detail += f", source {ref.group(1)}"
    return check("time:chrony", "time", "Clock sync (chrony)", ok, detail)


async def _nfs_exports() -> dict:
    rc, out, err = await run(["showmount", "-e", "--no-headers", "127.0.0.1"], 5.0)
    if rc == 127:
        return check("nfs:exports", "storage", "NFS exports", None, "showmount not installed")
    if rc != 0:
        return check("nfs:exports", "storage", "NFS exports", False, (err.strip() or f"exit {rc}")[:160])
    exports = [line.split()[0] for line in out.splitlines() if line.strip()]
    return check("nfs:exports", "storage", "NFS exports", bool(exports),
                 ", ".join(exports) if exports else "nothing exported")


async def _backup(cfg: Config) -> Optional[dict]:
    unit = cfg.health_backup_unit
    if not unit:
        return None
    rc, out, err = await run(["systemctl", "show", unit, "--timestamp=unix",
                              "-p", "Result", "-p", "ExecMainExitTimestamp", "-p", "ExecMainStatus",
                              "-p", "LoadState"], 3.0)
    label = f"Backup ({unit})"
    if rc != 0:
        return check("backup", "backup", label, None, (err.strip() or f"exit {rc}")[:160])
    props = dict(line.split("=", 1) for line in out.splitlines() if "=" in line)
    if props.get("LoadState") == "not-found":
        return check("backup", "backup", label, False, "unit not found - check health.backup_unit")
    stamp = props.get("ExecMainExitTimestamp", "").lstrip("@")
    if not stamp.isdigit() or stamp == "0":
        return check("backup", "backup", label, False, "has not run since boot")
    age_h = (time.time() - int(stamp)) / 3600
    result = props.get("Result", "?")
    ok = result == "success" and props.get("ExecMainStatus", "0") == "0" and age_h <= cfg.health_backup_max_age_h
    when = time.strftime("%Y-%m-%d %H:%M", time.localtime(int(stamp)))
    return check("backup", "backup", label, ok, f"last run {when} ({age_h:.1f} h ago), result {result}")


def _disks(cfg: Config) -> List[dict]:
    out = []
    for path in cfg.health_disk_paths:
        try:
            u = psutil.disk_usage(path)
        except OSError as exc:
            out.append(check(f"disk:{path}", "storage", f"Disk {path}", None, str(exc)[:120]))
            continue
        free_gb = u.free / 1024 ** 3
        out.append(check(f"disk:{path}", "storage", f"Disk {path}", u.percent < cfg.alert_disk_warn_pct,
                         f"{u.percent:.0f}% used, {free_gb:.1f} GiB free"))
    return out


async def run_checks(cfg: Config, dashboard: dict, streaming: List[str]) -> List[dict]:
    """dashboard: a cached /dashboard payload; streaming: Netdata children on mgmt01."""
    parts = await asyncio.gather(
        *(_service(s) for s in cfg.health_services),
        _chrony(),
        _nfs_exports(),
        _backup(cfg),
    )
    checks = [p for p in parts if p is not None]
    checks += await asyncio.to_thread(_disks, cfg)

    nodes = dashboard.get("nodes") or []
    slurm_nodes = [n for n in nodes if n.get("state") not in ("ONLINE", "DOWN", "UNKNOWN")]
    unresponsive = [n["name"] for n in slurm_nodes
                    if any(t in str(n.get("state", "")).upper() for t in ("DOWN", "NOT_RESPONDING", "FAIL"))
                    or str(n.get("state", "")).endswith("*")]
    checks.append(check("slurm:nodes", "slurm", "Slurm nodes responding", not unresponsive,
                        f"{len(slurm_nodes) - len(unresponsive)}/{len(slurm_nodes)} responding"
                        + (f"; not: {', '.join(unresponsive)}" if unresponsive else "")))

    expected = [n["name"] for n in nodes]
    short = {s.split(".")[0] for s in streaming}
    missing = [n for n in expected if n not in short]
    checks.append(check("netdata:children", "monitoring", "Netdata children streaming", not missing,
                        f"{len(expected) - len(missing)}/{len(expected)} streaming"
                        + (f"; missing: {', '.join(missing)}" if missing else "")))

    sw = dashboard.get("switch")
    if sw is not None:
        checks.append(check("switch:snmp", "network", f"Switch SNMP ({sw.get('host')})",
                            bool(sw.get("reachable")), sw.get("error") or "answering"))
    return checks
