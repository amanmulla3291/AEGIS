"""Per-node hardware telemetry from Netdata.

Two topologies are supported and `mode: auto` picks per node:
  parent - nodes stream to the Netdata on mgmt01; query /host/<child>/api/v1/...
  direct - each node runs its own Netdata on :19999

A node only goes through the parent path when the parent lists it in
mirrored_hosts, so an unknown /host/ name can never be answered with mgmt01's
own numbers.
"""
import asyncio
import logging
import time
from typing import Dict, List, Optional, Tuple

import httpx

from .config import Config, NodeCfg

log = logging.getLogger("aegis.netdata")

CPU_HINTS = ("coretemp", "k10temp", "zenpower", "package", "tctl", "tdie", "cpu")
SKIP_DIMS = ("crit", "max", "min", "alarm", "high", "low", "hyst")


def extract(allmetrics: dict) -> dict:
    """Pull cpu_pct, temp_c, load and memory out of an allmetrics?format=json blob."""
    result = {"cpu_pct": None, "temp_c": None, "load": None, "memory_mb": None}
    if not isinstance(allmetrics, dict):
        return result

    cpu = allmetrics.get("system.cpu")
    if isinstance(cpu, dict):
        dims = cpu.get("dimensions") or {}
        busy = [
            d.get("value") for k, d in dims.items()
            if k != "idle" and isinstance(d, dict) and isinstance(d.get("value"), (int, float))
        ]
        if busy:
            result["cpu_pct"] = round(min(100.0, max(0.0, float(sum(busy)))), 1)

    load = allmetrics.get("system.load")
    if isinstance(load, dict):
        v = ((load.get("dimensions") or {}).get("load1") or {}).get("value")
        if isinstance(v, (int, float)):
            result["load"] = round(float(v), 2)

    ram = allmetrics.get("system.ram")
    if isinstance(ram, dict):
        vals = [
            d.get("value") for d in (ram.get("dimensions") or {}).values()
            if isinstance(d, dict) and isinstance(d.get("value"), (int, float))
        ]
        if vals and (ram.get("units") or "").lower() in ("mib", "mb"):
            result["memory_mb"] = int(round(sum(vals)))

    preferred: List[float] = []
    others: List[float] = []
    for chart_id, chart in allmetrics.items():
        if not isinstance(chart, dict):
            continue
        context = str(chart.get("context") or "").lower()
        units = str(chart.get("units") or "").lower()
        if "temp" not in context and "temp" not in chart_id.lower():
            continue
        if not ("celsius" in units or "°c" in units or units == "c"):
            continue
        hay = f"{chart_id} {context} {chart.get('family') or ''} {chart.get('name') or ''}".lower()
        bucket = preferred if any(h in hay for h in CPU_HINTS) else others
        for dim_name, dim in (chart.get("dimensions") or {}).items():
            if any(s in dim_name.lower() for s in SKIP_DIMS) or not isinstance(dim, dict):
                continue
            v = dim.get("value")
            if isinstance(v, (int, float)) and -20.0 < v < 150.0:
                bucket.append(float(v))
    temps = preferred or others
    if temps:
        result["temp_c"] = round(max(temps), 1)
    return result


class NetdataClient:
    def __init__(self, cfg: Config):
        self.cfg = cfg
        self.client = httpx.AsyncClient(timeout=cfg.netdata_timeout_s)
        self._mirrored: List[str] = []
        self._mirrored_at = 0.0
        self._backoff: Dict[str, float] = {}

    async def close(self) -> None:
        await self.client.aclose()

    async def _get_json(self, url: str) -> Optional[dict]:
        try:
            r = await self.client.get(url)
        except httpx.HTTPError:
            return None
        if r.status_code != 200:
            return None
        try:
            return r.json()
        except ValueError:
            return None

    async def _allmetrics(self, base: str) -> Optional[dict]:
        data = await self._get_json(f"{base}/api/v1/allmetrics?format=json")
        if data is None:  # v1 is deprecated upstream; v3 serves the same shape
            data = await self._get_json(f"{base}/api/v3/allmetrics?format=json")
        return data

    async def _refresh_mirrored(self) -> None:
        if time.monotonic() - self._mirrored_at < 60:
            return
        info = await self._get_json(f"{self.cfg.netdata_url}/api/v1/info")
        hosts = (info or {}).get("mirrored_hosts") or []
        self._mirrored = [str(h) for h in hosts]
        # Retry soon if the parent didn't answer; otherwise re-read once a minute
        # so a child that starts streaming later is picked up.
        self._mirrored_at = time.monotonic() - (50 if info is None else 0)
        for name in list(self._backoff):
            if self._parent_name(NodeCfg(name=name)):
                self._backoff.pop(name, None)

    def _parent_name(self, node: NodeCfg) -> Optional[str]:
        wanted = [n for n in (node.netdata_host, node.name) if n]
        for w in wanted:
            for h in self._mirrored:
                if h == w or h.split(".")[0] == w.split(".")[0]:
                    return h
        return None

    async def node_metrics(self, node: NodeCfg) -> Tuple[dict, str]:
        """Returns (metrics, source) where source is parent|direct|none."""
        empty = extract({})
        mode = self.cfg.netdata_mode
        if mode == "off":
            return empty, "none"
        if self._backoff.get(node.name, 0) > time.monotonic():
            return empty, "none"

        if mode in ("auto", "parent"):
            child = self._parent_name(node)
            if child is None and mode == "parent":
                child = node.netdata_host or node.name
            if child:
                data = await self._allmetrics(f"{self.cfg.netdata_url}/host/{child}")
                if data:
                    return extract(data), "parent"

        if mode in ("auto", "direct"):
            data = await self._allmetrics(f"http://{node.target}:{self.cfg.netdata_direct_port}")
            if data:
                return extract(data), "direct"

        # Nothing answered; don't hammer a dead or Netdata-less node every poll.
        self._backoff[node.name] = time.monotonic() + 30
        return empty, "none"

    async def all_nodes(self, nodes: List[NodeCfg]) -> Dict[str, Tuple[dict, str]]:
        # Refresh the parent's child list once, before fanning out, so no node
        # races past an empty list and falls back to a direct probe.
        if self.cfg.netdata_mode in ("auto", "parent"):
            await self._refresh_mirrored()
        results = await asyncio.gather(*(self.node_metrics(n) for n in nodes))
        return {n.name: r for n, r in zip(nodes, results)}
