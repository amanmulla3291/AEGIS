"""Slurm state via sinfo/squeue format strings (stable across Slurm versions,
unlike --json whose schema moves with the data_parser plugin)."""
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
