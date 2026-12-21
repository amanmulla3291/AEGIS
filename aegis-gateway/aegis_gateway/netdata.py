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

    # ------------------------------------------------------------ alarms, history, SMART

    @property
    def streaming(self) -> List[str]:
        return list(self._mirrored)

    async def _node_base(self, node: NodeCfg) -> Optional[str]:
        """Netdata base URL that answers for this node (parent /host/<child> or direct)."""
        mode = self.cfg.netdata_mode
        if mode == "off":
            return None
        if mode in ("auto", "parent"):
            await self._refresh_mirrored()
            child = self._parent_name(node)
            if child:
                return f"{self.cfg.netdata_url}/host/{child}"
        if mode in ("auto", "direct"):
            base = f"http://{node.target}:{self.cfg.netdata_direct_port}"
            if await self._get_json(f"{base}/api/v1/info") is not None:
                return base
        return None

    async def alarms(self, nodes: List[NodeCfg], head_name: str) -> List[dict]:
        """Raised (WARNING/CRITICAL) Netdata alarms on mgmt01 and every node."""
        async def one(host: str, base: Optional[str]) -> List[dict]:
            if base is None:
                return []
            data = await self._get_json(f"{base}/api/v1/alarms")
            out = []
            for key, a in ((data or {}).get("alarms") or {}).items():
                if not isinstance(a, dict):
                    continue
                status = str(a.get("status", "")).upper()
                if status not in ("WARNING", "CRITICAL"):
                    continue
                out.append({
                    "host": host,
                    "name": str(a.get("name") or key),
                    "chart": str(a.get("chart") or ""),
                    "status": status,
                    "summary": str(a.get("summary") or a.get("info") or a.get("name") or key)[:200],
                    "value": str(a.get("value_string") or ""),
                    "since": a.get("last_status_change"),
                })
            return out

        if self.cfg.netdata_mode == "off":
            return []
        bases = await asyncio.gather(*(self._node_base(n) for n in nodes))
        parts = await asyncio.gather(
            one(head_name, self.cfg.netdata_url),
            *(one(n.name, b) for n, b in zip(nodes, bases)),
        )
        return [a for p in parts for a in p]

    async def _data(self, base: str, chart: str, after_s: int, points: int) -> Optional[dict]:
        url = (f"{base}/api/v1/data?chart={chart}&after=-{after_s}&points={points}"
               f"&group=average&format=json&options=seconds,flip,abs")
        data = await self._get_json(url)
        if not isinstance(data, dict) or not isinstance(data.get("data"), list):
            return None
        return data

    @staticmethod
    def _series(data: Optional[dict], fn) -> List[list]:
        """[[t, value], ...] from a /api/v1/data json payload via fn(labels->values dict)."""
        if not data:
            return []
        labels = data.get("labels") or []
        out = []
        for row in data["data"]:
            if not isinstance(row, list) or len(row) != len(labels):
                continue
            values = {l: v for l, v in zip(labels[1:], row[1:]) if isinstance(v, (int, float))}
            v = fn(values)
            if v is not None:
                out.append([int(row[0]), round(float(v), 2)])
        return out

    async def _temp_chart(self, base: str) -> Optional[str]:
        charts = ((await self._get_json(f"{base}/api/v1/charts")) or {}).get("charts") or {}
        preferred, others = [], []
        for cid, c in charts.items():
            if not isinstance(c, dict):
                continue
            context = str(c.get("context") or "").lower()
            units = str(c.get("units") or "").lower()
            if ("temp" not in context and "temp" not in cid.lower()) or "alarm" in context:
                continue
            if not ("celsius" in units or "°c" in units or units == "c"):
                continue
            hay = f"{cid} {context} {c.get('family') or ''}".lower()
            (preferred if any(h in hay for h in CPU_HINTS) else others).append(cid)
        pick = sorted(preferred) or sorted(others)
        return pick[0] if pick else None

    async def history(self, node: NodeCfg, minutes: int, points: int = 120) -> Optional[dict]:
        base = await self._node_base(node)
        if base is None:
            return None
        after = minutes * 60
        temp_chart = await self._temp_chart(base)
        cpu, ram, load, net, temp = await asyncio.gather(
            self._data(base, "system.cpu", after, points),
            self._data(base, "system.ram", after, points),
            self._data(base, "system.load", after, points),
            self._data(base, "system.net", after, points),
            self._data(base, temp_chart, after, points) if temp_chart else asyncio.sleep(0, None),
        )

        def cpu_pct(v):
            busy = [x for k, x in v.items() if k != "idle"]
            return min(100.0, sum(busy)) if busy else None

        def ram_pct(v):
            total = sum(v.values())
            return 100.0 * v.get("used", 0.0) / total if total else None

        def temp_c(v):
            vals = [x for k, x in v.items() if not any(s in k.lower() for s in SKIP_DIMS) and -20 < x < 150]
            return max(vals) if vals else None

        return {
            "cpu_pct": self._series(cpu, cpu_pct),
            "ram_pct": self._series(ram, ram_pct),
            "load": self._series(load, lambda v: v.get("load1")),
            "net_in_kbps": self._series(net, lambda v: v.get("received")),
            "net_out_kbps": self._series(net, lambda v: v.get("sent")),
            "temp_c": self._series(temp, temp_c),
        }

    async def smart(self, node: NodeCfg) -> List[dict]:
        """Current smartctl.* values (health, temperature, sector counts) per disk."""
        base = await self._node_base(node)
        if base is None:
            return []
        data = await self._allmetrics(base) or {}
        wanted = ("smart_status", "temperature", "reallocated", "pending", "uncorrectable",
                  "power_on", "media_errors", "percentage_used", "critical_warning")
        out = []
        for cid, chart in sorted(data.items()):
            if not isinstance(chart, dict):
                continue
            context = str(chart.get("context") or "")
            if not context.startswith("smartctl.") or not any(w in context for w in wanted):
                continue
            values = {
                str(d.get("name") or k): d.get("value")
                for k, d in (chart.get("dimensions") or {}).items()
                if isinstance(d, dict) and isinstance(d.get("value"), (int, float))
            }
            if values:
                out.append({"chart": cid, "context": context, "family": chart.get("family"),
                            "units": chart.get("units"), "values": values})
        return out
