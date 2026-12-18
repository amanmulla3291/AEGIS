"""Slurm state via sinfo/squeue format strings (stable across Slurm versions,
unlike --json whose schema moves with the data_parser plugin)."""
import time
from typing import Dict, List, Optional, Tuple

from .config import Config
from .proc import run

# Reason (%E) and job name (%j) go last so a '|' inside them cannot shift fields.
SINFO_FORMAT = "%N|%T|%C|%m|%e|%O|%P|%E"
SQUEUE_FORMAT = "%i|%u|%P|%T|%M|%l|%D|%N|%r|%j"


def _int(value: str) -> Optional[int]:
    try:
        return int(value.strip())
    except (ValueError, AttributeError):
        return None


def _float(value: str) -> Optional[float]:
    try:
        return float(value.strip())
    except (ValueError, AttributeError):
        return None


def parse_sinfo(text: str) -> Dict[str, dict]:
    nodes: Dict[str, dict] = {}
    for line in text.splitlines():
        if not line.strip():
            continue
        parts = line.split("|", 7)
        if len(parts) < 8:
            continue
        name, state, cpus, mem, free, load, partition, reason = (p.strip() for p in parts)
        partition = partition.rstrip("*")          # '*' marks the default partition
        if name in nodes:                          # -N repeats a node per partition
            existing = nodes[name]
            if partition and partition not in (existing["partition"] or "").split(","):
                existing["partition"] = ",".join(filter(None, [existing["partition"], partition]))
            continue
        aiot = [_int(x) for x in cpus.split("/")] if cpus.count("/") == 3 else [None] * 4
        nodes[name] = {
            "name": name,
            "state": state.upper(),
            "partition": partition or None,
            "cpus": cpus if cpus.count("/") == 3 else None,
            "cpus_alloc": aiot[0],
            "cpus_idle": aiot[1],
            "cpus_other": aiot[2],
            "cpus_total": aiot[3],
            "memory_mb": _int(mem),
            "free_mem_mb": _int(free),
            "load": _float(load),
            "reason": "" if reason.lower() in ("none", "(null)", "n/a") else reason,
        }
    return nodes


def parse_squeue(text: str) -> List[dict]:
    jobs = []
    for line in text.splitlines():
        if not line.strip():
            continue
        parts = line.split("|", 9)
        if len(parts) < 10:
            continue
        job_id, user, partition, state, runtime, limit, count, nodes, reason, name = parts
        reason = reason.strip()
        jobs.append({
            "job_id": job_id.strip(),
            "name": name.strip() or None,
            "user": user.strip() or None,
            "partition": partition.strip() or None,
            "state": state.strip().upper(),
            "runtime": runtime.strip() or None,
            "time_limit": limit.strip() or None,
            "node_count": _int(count),
            "nodes": nodes.strip() or None,
            "reason": "" if reason in ("None", "(null)") else reason,
        })
    return jobs


async def collect_nodes(cfg: Config) -> Tuple[Optional[Dict[str, dict]], Optional[str]]:
    rc, out, err = await run(
        [cfg.slurm_cmd("sinfo"), "-N", "-h", "-o", SINFO_FORMAT], cfg.slurm_timeout_s
    )
    if rc != 0:
        return None, (err.strip() or f"sinfo exited {rc}")[:200]
    return parse_sinfo(out), None


async def collect_jobs(cfg: Config) -> Tuple[List[dict], Optional[str]]:
    rc, out, err = await run(
        [cfg.slurm_cmd("squeue"), "-h", "-a", "-o", SQUEUE_FORMAT], cfg.slurm_timeout_s
    )
    if rc != 0:
        return [], (err.strip() or f"squeue exited {rc}")[:200]
    return parse_squeue(out), None


# ---------------------------------------------------------------- job history (sacct)
# A control character as delimiter: unlike '|', it cannot appear in a job name.
SACCT_SEP = "\x1f"
HISTORY_FIELDS = ["JobID", "JobIDRaw", "User", "Account", "Partition", "State", "ExitCode",
                  "Submit", "Start", "End", "Elapsed", "NNodes", "AllocCPUS", "NodeList", "JobName"]
DETAIL_FIELDS = ["JobID", "JobIDRaw", "User", "Account", "Partition", "State", "ExitCode",
                 "DerivedExitCode", "Submit", "Start", "End", "Elapsed", "Timelimit", "NNodes",
                 "AllocCPUS", "ReqMem", "MaxRSS", "TotalCPU", "CPUTime", "NodeList", "WorkDir",
                 "Reason", "JobName"]
# sacct --state codes for the filter chips the app offers.
HISTORY_STATES = {"COMPLETED": "CD", "FAILED": "F", "CANCELLED": "CA", "TIMEOUT": "TO",
                  "OUT_OF_MEMORY": "OOM", "NODE_FAIL": "NF", "RUNNING": "R", "PENDING": "PD",
                  "PREEMPTED": "PR", "BOOT_FAIL": "BF", "DEADLINE": "DL", "REQUEUED": "RQ",
                  "SUSPENDED": "S"}
HISTORY_TIMEOUT_S = 12.0
_EMPTY = ("", "Unknown", "None", "None assigned", "(null)", "N/A")


def _clean(value: str) -> Optional[str]:
    value = value.strip()
    return None if value in _EMPTY else value


def _exit(code: Optional[str]) -> Tuple[Optional[int], Optional[int]]:
    """'1:0' -> (exit status 1, signal 0)."""
    if not code or ":" not in code:
        return None, None
    status, signal = code.split(":", 1)
    return _int(status), _int(signal)


def _mem_mb(value: Optional[str]) -> Optional[float]:
    """sacct memory like '1834524K', '2.5G', '512M' -> MiB."""
    if not value:
        return None
    units = {"K": 1 / 1024, "M": 1.0, "G": 1024.0, "T": 1024.0 * 1024}
    v = value.strip().upper()
    mult = units.get(v[-1:], None)
    number = _float(v[:-1] if mult else v)
    if number is None:
        return None
    return round(number * (mult if mult else 1 / (1024 * 1024)), 1)


def _record(fields: List[str], line: str) -> Optional[Dict[str, Optional[str]]]:
    parts = line.split(SACCT_SEP, len(fields) - 1)
    if len(parts) < len(fields):
        return None
    return {f: _clean(p) for f, p in zip(fields, parts)}


def _job_json(r: Dict[str, Optional[str]]) -> dict:
    state = (r.get("State") or "UNKNOWN").upper()
    state, _, detail = state.partition(" ")      # 'CANCELLED by 1000'
    status, signal = _exit(r.get("ExitCode"))
    return {
        "job_id": r.get("JobID"),
        "job_id_raw": r.get("JobIDRaw"),
        "name": r.get("JobName"),
        "user": r.get("User"),
        "account": r.get("Account"),
        "partition": r.get("Partition"),
        "state": state,
        "state_detail": detail.lower() or None,
        "exit_code": r.get("ExitCode"),
        "exit_status": status,
        "exit_signal": signal,
        "submit": r.get("Submit"),
        "start": r.get("Start"),
        "end": r.get("End"),
        "elapsed": r.get("Elapsed"),
        "node_count": _int(r.get("NNodes") or ""),
        "cpus": _int(r.get("AllocCPUS") or ""),
        "nodes": r.get("NodeList"),
    }


def parse_history(text: str) -> List[dict]:
    jobs = []
    for line in text.splitlines():
        rec = _record(HISTORY_FIELDS, line) if line.strip() else None
        if rec and rec.get("JobID"):
            jobs.append(_job_json(rec))
    return jobs


def parse_detail(text: str) -> Optional[dict]:
    job, steps = None, []
    for line in text.splitlines():
        rec = _record(DETAIL_FIELDS, line) if line.strip() else None
        if not rec or not rec.get("JobID"):
            continue
        if "." not in rec["JobID"]:
            if job is None:
                job = rec
            continue
        step = _job_json(rec)
        step["step"] = rec["JobID"].split(".", 1)[1]
        step.update({
            "max_rss": rec.get("MaxRSS"),
            "max_rss_mb": _mem_mb(rec.get("MaxRSS")),
            "total_cpu": rec.get("TotalCPU"),
            "cpu_time": rec.get("CPUTime"),
        })
        steps.append(step)
    if job is None:
        return None
    out = _job_json(job)
    out.update({
        "derived_exit_code": job.get("DerivedExitCode"),
        "time_limit": job.get("Timelimit"),
        "req_mem": job.get("ReqMem"),
        "total_cpu": job.get("TotalCPU"),
        "cpu_time": job.get("CPUTime"),
        "work_dir": job.get("WorkDir"),
        "reason": job.get("Reason"),
    })
    peaks = [s["max_rss_mb"] for s in steps if s["max_rss_mb"] is not None]
    out["max_rss_mb"] = max(peaks) if peaks else None
    out["steps"] = steps
    return out


def _sacct_base(cfg: Config, fields: List[str]) -> List[str]:
    return [cfg.slurm_cmd("sacct"), "--noheader", "--parsable2", f"--delimiter={SACCT_SEP}",
            "--format=" + ",".join(fields)]


async def collect_history(cfg: Config, days: int, state: Optional[str], user: Optional[str],
                          limit: int) -> Tuple[Optional[List[dict]], Optional[str], bool]:
    since = time.strftime("%Y-%m-%dT%H:%M:%S", time.localtime(time.time() - days * 86400))
    cmd = _sacct_base(cfg, HISTORY_FIELDS) + ["--allusers", "--allocations", "--starttime", since,
                                              "--endtime", "now"]
    if state:
        cmd += ["--state", HISTORY_STATES[state]]
    if user:
        cmd += ["--user", user]
    rc, out, err = await run(cmd, HISTORY_TIMEOUT_S)
    if rc != 0:
        return None, (err.strip() or f"sacct exited {rc}")[:300], False
    jobs = parse_history(out)
    jobs.reverse()                     # sacct lists oldest first; the log reads newest first
    return jobs[:limit], None, len(jobs) > limit


async def collect_detail(cfg: Config, job_id: str) -> Tuple[Optional[dict], Optional[str]]:
    rc, out, err = await run(_sacct_base(cfg, DETAIL_FIELDS) + ["--jobs", job_id], HISTORY_TIMEOUT_S)
    if rc != 0:
        return None, (err.strip() or f"sacct exited {rc}")[:300]
    return parse_detail(out), None
