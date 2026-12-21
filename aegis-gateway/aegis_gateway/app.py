"""HTTP surface consumed by the AEGIS Android app (see its docs/API_CONTRACT.md)."""
import asyncio
import hmac
import logging
import re
import socket
import time
from contextlib import asynccontextmanager
from typing import Dict, List, Optional

from fastapi import Depends, FastAPI, HTTPException, Query, Request
from pydantic import BaseModel

from . import __version__, alerts as alert_rules, health, slurm
from .audit import Audit
from .slurm import HISTORY_STATES
from .actions import JOB_ID_RE, SINGLE_JOB_RE, clean_reason, read_output, run_privileged, send_wol
from .config import Config, NodeCfg
from .head import head_metrics
from .netdata import NetdataClient
from .switch import SwitchPoller

log = logging.getLogger("aegis.gateway")


class DrainBody(BaseModel):
    reason: Optional[str] = None


async def _tcp_alive(host: str, port: int, timeout: float = 1.0) -> bool:
    try:
        _, writer = await asyncio.wait_for(asyncio.open_connection(host, port), timeout)
        writer.close()
        return True
    except (OSError, asyncio.TimeoutError):
        return False


class Dashboard:
    def __init__(self, cfg: Config):
        self.cfg = cfg
        self.netdata = NetdataClient(cfg)
        self.switch = SwitchPoller(cfg)
        self.slurm_nodes: set = set()
        self._lock = asyncio.Lock()
        self._cached: Optional[dict] = None
        self._cached_at = 0.0
        self.tracker = alert_rules.AlertTracker()
        self._health: Optional[List[dict]] = None
        self._health_at = 0.0
        self._health_lock = asyncio.Lock()

    async def health(self) -> List[dict]:
        async with self._health_lock:   # systemctl/chronyc/showmount: at most every 30 s
            if self._health is None or time.monotonic() - self._health_at > 30:
                d = await self.get()
                self._health = await health.run_checks(self.cfg, d, self.netdata.streaming)
                self._health_at = time.monotonic()
            return self._health

    async def failed_jobs(self) -> List[dict]:
        hours = self.cfg.alert_failed_jobs_h
        if hours <= 0:
            return []
        jobs, _err, _trunc = await slurm.collect_history(
            self.cfg, max(1, -(-hours // 24)), None, None, 1000)
        cutoff = time.time() - hours * 3600
        recent = []
        for j in jobs or []:
            if j.get("state") not in alert_rules.FAILED_STATES or not j.get("end"):
                continue
            try:
                ended = time.mktime(time.strptime(j["end"][:19], "%Y-%m-%dT%H:%M:%S"))
            except ValueError:
                continue
            if ended >= cutoff:
                recent.append(j)
        return recent

    async def alerts(self) -> List[dict]:
        d = await self.get()
        alarms, failed, checks = await asyncio.gather(
            self.netdata.alarms(self._node_cfgs(), self.cfg.head_name),
            self.failed_jobs(),
            self.health(),
        )
        found = (alert_rules.node_alerts(self.cfg, d.get("nodes") or [])
                 + alert_rules.switch_alerts(d.get("switch"))
                 + alert_rules.netdata_alerts(alarms)
                 + alert_rules.job_alerts(failed)
                 + alert_rules.health_alerts(checks))
        return self.tracker.stamp(found)

    def invalidate(self) -> None:
        self._cached = None

    def known(self, name: str) -> bool:
        return name in self.slurm_nodes or self.cfg.node(name) is not None

    def _node_cfgs(self) -> List[NodeCfg]:
        cfgs = list(self.cfg.nodes)
        listed = {n.name for n in cfgs}
        cfgs += [NodeCfg(name=n) for n in sorted(self.slurm_nodes - listed)]
        return cfgs

    async def get(self) -> dict:
        async with self._lock:  # concurrent phones share one collection
            if self._cached and time.monotonic() - self._cached_at < self.cfg.cache_s:
                return self._cached
            self._cached = await self._collect()
            self._cached_at = time.monotonic()
            return self._cached

    async def _collect(self) -> dict:
        cfg = self.cfg
        guess = self._node_cfgs()
        (sinfo, sinfo_err), (jobs, _), fabric, telemetry, head = await asyncio.gather(
            slurm.collect_nodes(cfg),
            slurm.collect_jobs(cfg),
            self.switch.poll(),
            self.netdata.all_nodes(guess),
            asyncio.to_thread(head_metrics, cfg.head_name),
        )
        if sinfo is not None:
            self.slurm_nodes = set(sinfo)

        order = self._node_cfgs()
        non_slurm = [n for n in order if sinfo is not None and n.name not in sinfo]
        alive = await asyncio.gather(*(_tcp_alive(n.target, cfg.probe_port) for n in non_slurm))
        alive_map = {n.name: a for n, a in zip(non_slurm, alive)}

        nodes = []
        for n in order:
            hw, source = telemetry.get(n.name, ({}, "none"))
            if sinfo is not None and n.name in sinfo:
                entry = dict(sinfo[n.name])
            elif sinfo is None:
                entry = {"name": n.name, "state": "UNKNOWN",
                         "reason": f"Slurm unavailable: {sinfo_err}"}
            else:  # login nodes and other hosts Slurm does not schedule
                entry = {"name": n.name,
                         "state": "ONLINE" if alive_map.get(n.name) else "DOWN",
                         "partition": n.partition, "reason": ""}
            if entry.get("load") is None and hw.get("load") is not None:
                entry["load"] = hw["load"]
            if entry.get("memory_mb") is None and hw.get("memory_mb") is not None:
                entry["memory_mb"] = hw["memory_mb"]
            entry["hw"] = {"temp_c": hw.get("temp_c"), "cpu_pct": hw.get("cpu_pct")}
            entry["telemetry_source"] = source  # parent|direct|none; the app ignores it
            nodes.append(entry)

        return {
            "generated_at": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
            "head": head,
            "nodes": nodes,
            "jobs": jobs,
            "switch": fabric,
        }


def create_app(cfg: Config) -> FastAPI:
    dash = Dashboard(cfg)

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        log.info("AEGIS gateway %s on %s:%s, %d configured node(s), switch %s, netdata %s",
                 __version__, cfg.listen_host, cfg.listen_port, len(cfg.nodes),
                 cfg.switch_host if cfg.switch_enabled else "off", cfg.netdata_mode)
        yield
        await dash.netdata.close()

    app = FastAPI(title="AEGIS gateway", version=__version__, lifespan=lifespan,
                  docs_url=None, redoc_url=None, openapi_url=None)
    app.state.dashboard = dash
    audit = Audit(cfg.audit_file)

    def caller(request: Request) -> str:
        # `tailscale serve` adds the tailnet identity of whoever made the call.
        who = request.headers.get("tailscale-user-login")
        peer = request.headers.get("x-forwarded-for") or (request.client.host if request.client else "?")
        return f"{who} ({peer})" if who else peer

    async def require_token(request: Request) -> None:
        header = request.headers.get("authorization", "")
        supplied = header[7:].strip() if header.lower().startswith("bearer ") else ""
        if not supplied or not hmac.compare_digest(supplied.encode(), cfg.token.encode()):
            log.warning("rejected request to %s from %s", request.url.path, caller(request))
            raise HTTPException(401, "Invalid or missing Bearer token",
                                headers={"WWW-Authenticate": "Bearer"})

    def require_node(name: str) -> None:
        if not dash.known(name):
            raise HTTPException(404, f"Unknown node {name}")

    async def privileged(request: Request, args: List[str], ok_message: str) -> Dict[str, object]:
        ok, detail = await run_privileged(cfg, args)
        log.info("action %s by %s -> %s %s", " ".join(args[:2]), caller(request),
                 "ok" if ok else "FAILED", "" if ok else detail)
        note = detail if not ok else (args[2] if len(args) > 2 else "")   # failure text, or drain reason
        audit.record(caller(request), args[0], args[1] if len(args) > 1 else "", ok, note)
        dash.invalidate()  # the app refreshes right after an action; give it fresh state
        if not ok:
            raise HTTPException(502, detail)
        return {"ok": True, "message": ok_message}

    @app.get("/healthz")
    async def healthz():
        return {"ok": True}

    @app.get("/api/v1/dashboard", dependencies=[Depends(require_token)])
    async def dashboard():
        return await dash.get()

    @app.post("/api/v1/nodes/{name}/drain", dependencies=[Depends(require_token)])
    async def drain(name: str, request: Request, body: Optional[DrainBody] = None):
        require_node(name)
        reason = clean_reason(body.reason if body else "")
        return await privileged(request, ["drain", name, reason], f"{name} draining: {reason}")

    @app.post("/api/v1/nodes/{name}/resume", dependencies=[Depends(require_token)])
    async def resume(name: str, request: Request):
        require_node(name)
        return await privileged(request, ["resume", name], f"{name} resumed")

    @app.post("/api/v1/nodes/{name}/reboot", dependencies=[Depends(require_token)])
    async def reboot(name: str, request: Request):
        require_node(name)
        return await privileged(request, ["reboot", name], f"Reboot issued to {name}")

    @app.post("/api/v1/nodes/{name}/wol", dependencies=[Depends(require_token)])
    async def wol(name: str, request: Request):
        require_node(name)
        node = cfg.node(name)
        if node is None or not node.mac:
            raise HTTPException(409, f"No MAC address configured for {name} in config.yaml")
        try:
            await asyncio.to_thread(send_wol, cfg, node.mac)
        except OSError as exc:
            log.warning("wol %s by %s FAILED: %s", name, caller(request), exc)
            audit.record(caller(request), "wol", name, False, str(exc))
            raise HTTPException(502, f"Could not send magic packet: {exc}")
        log.info("action wol %s (%s) by %s -> ok", name, node.mac, caller(request))
        audit.record(caller(request), "wol", name, True, node.mac)
        dash.invalidate()
        return {"ok": True, "message": f"Magic packet sent to {name}", "node": name}

    USER_RE = re.compile(r"^[a-z_][a-z0-9_.-]{0,31}$")

    @app.get("/api/v1/jobs/history", dependencies=[Depends(require_token)])
    async def history(days: int = Query(7, ge=1, le=90), state: Optional[str] = None,
                      user: Optional[str] = None, limit: int = Query(300, ge=1, le=1000)):
        state = state.upper() if state else None
        if state and state not in HISTORY_STATES:
            raise HTTPException(400, f"state must be one of {', '.join(HISTORY_STATES)}")
        if user and not USER_RE.match(user):
            raise HTTPException(400, "invalid user name")
        jobs, err, truncated = await slurm.collect_history(cfg, days, state, user, limit)
        if jobs is None:
            raise HTTPException(502, f"sacct: {err}")
        return {"generated_at": time.strftime("%Y-%m-%dT%H:%M:%S%z"), "days": days,
                "truncated": truncated, "jobs": jobs}

    @app.get("/api/v1/jobs/{job_id}", dependencies=[Depends(require_token)])
    async def job_detail(job_id: str):
        if not SINGLE_JOB_RE.match(job_id):
            raise HTTPException(400, f"{job_id!r} is not a single Slurm job id")
        job, err = await slurm.collect_detail(cfg, job_id)
        if err:
            raise HTTPException(502, f"sacct: {err}")
        if job is None:
            raise HTTPException(404, f"Job {job_id} not found in Slurm accounting")
        return job

    @app.get("/api/v1/jobs/{job_id}/output", dependencies=[Depends(require_token)])
    async def job_output(job_id: str, request: Request, stream: str = "out",
                         max_kb: int = Query(256, ge=1, le=1024)):
        if not SINGLE_JOB_RE.match(job_id):
            raise HTTPException(400, f"{job_id!r} is not a single Slurm job id")
        if stream not in ("out", "err"):
            raise HTTPException(400, "stream must be out or err")
        ok, result = await read_output(cfg, job_id, stream, max_kb * 1024)
        log.info("output %s %s by %s -> %s", job_id, stream, caller(request),
                 result.get("path") if ok else "FAILED " + result["detail"])
        audit.record(caller(request), "output", f"{job_id} {stream}", ok,
                     result.get("path") if ok else result["detail"])
        if not ok:
            raise HTTPException(502, result["detail"])
        return result

    # ---- monitoring: alerts, health, audit, node detail, switch counters ----

    @app.get("/api/v1/alerts", dependencies=[Depends(require_token)])
    async def get_alerts():
        found = await dash.alerts()
        counts = {k: sum(1 for a in found if a["severity"] == k) for k in ("critical", "warning", "info")}
        return {"generated_at": time.strftime("%Y-%m-%dT%H:%M:%S%z"), "counts": counts, "alerts": found}

    @app.get("/api/v1/health", dependencies=[Depends(require_token)])
    async def get_health():
        checks = await dash.health()
        return {"generated_at": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
                "ok": all(c["ok"] is not False for c in checks),
                "failing": sum(1 for c in checks if c["ok"] is False), "checks": checks}

    @app.get("/api/v1/audit", dependencies=[Depends(require_token)])
    async def get_audit(limit: int = Query(200, ge=1, le=1000), action: Optional[str] = None):
        if action and not re.match(r"^[a-z]{1,20}$", action):
            raise HTTPException(400, "invalid action filter")
        return {"entries": await asyncio.to_thread(audit.read, limit, action)}

    @app.get("/api/v1/nodes/{name}/detail", dependencies=[Depends(require_token)])
    async def node_detail(name: str, minutes: int = Query(60, ge=5, le=1440)):
        require_node(name)
        node = cfg.node(name) or NodeCfg(name=name)
        series, smart, alarms = await asyncio.gather(
            dash.netdata.history(node, minutes),
            dash.netdata.smart(node),
            dash.netdata.alarms([node], cfg.head_name),
        )
        return {"name": name, "minutes": minutes, "telemetry": series is not None,
                "series": series or {}, "smart": smart,
                "alarms": [a for a in alarms if a["host"] == name]}

    @app.get("/api/v1/switch/counters", dependencies=[Depends(require_token)])
    async def switch_counters():
        return await dash.switch.counters()

    @app.delete("/api/v1/jobs/{job_id}", dependencies=[Depends(require_token)])
    async def cancel(job_id: str, request: Request):
        if not JOB_ID_RE.match(job_id):
            raise HTTPException(400, f"{job_id!r} is not a Slurm job id")
        return await privileged(request, ["cancel", job_id], f"scancel {job_id} accepted")

    return app
