"""D-Link DGS-1250-52X link state over SNMP (IF-MIB), via net-snmp's snmpget.

Numeric OIDs are used so no MIB files need to be installed on mgmt01.
  ifOperStatus  1.3.6.1.2.1.2.2.1.8.<ifIndex>      1=up 2=down ...
  ifHighSpeed   1.3.6.1.2.1.31.1.1.1.15.<ifIndex>  Mbps
"""
import time
from typing import List, Optional

from .config import Config
from .proc import run

OPER_STATUS = "1.3.6.1.2.1.2.2.1.8"
HIGH_SPEED = "1.3.6.1.2.1.31.1.1.1.15"
# Traffic and error counters (64-bit octets from IF-MIB ifXTable).
COUNTERS = {
    "in_octets": "1.3.6.1.2.1.31.1.1.1.6",    # ifHCInOctets
    "out_octets": "1.3.6.1.2.1.31.1.1.1.10",  # ifHCOutOctets
    "in_errors": "1.3.6.1.2.1.2.2.1.14",      # ifInErrors
    "out_errors": "1.3.6.1.2.1.2.2.1.20",     # ifOutErrors
    "in_discards": "1.3.6.1.2.1.2.2.1.13",    # ifInDiscards
    "out_discards": "1.3.6.1.2.1.2.2.1.19",   # ifOutDiscards
}
CHUNK = 20  # varbinds per request; well inside the DGS-1250's PDU limit


def _auth_args(cfg: Config) -> List[str]:
    if cfg.switch_snmp_version.lower() in ("3", "v3"):
        v3 = cfg.switch_v3
        args = ["-v3", "-l", v3.get("level", "authPriv"), "-u", v3.get("user", "")]
        if v3.get("auth_protocol"):
            args += ["-a", v3["auth_protocol"], "-A", v3.get("auth_password", "")]
        if v3.get("priv_protocol"):
            args += ["-x", v3["priv_protocol"], "-X", v3.get("priv_password", "")]
        return args
    version = "-v1" if cfg.switch_snmp_version in ("1", "v1") else "-v2c"
    return [version, "-c", cfg.switch_community]


def _value(line: str) -> Optional[int]:
    line = line.strip().strip('"')
    if not line or "no such" in line.lower():
        return None
    token = line.split()[0]
    if "(" in token:                      # "up(1)" when -Oe is ignored
        token = token[token.index("(") + 1:].rstrip(")")
    try:
        return int(token)
    except ValueError:
        return {"up": 1, "down": 2}.get(token.lower())


class SwitchPoller:
    def __init__(self, cfg: Config):
        self.cfg = cfg
        self._cached: Optional[dict] = None
        self._cached_at = 0.0
        self._last_good_ports: Optional[List[dict]] = None
        self._prev_counters: Optional[dict] = None   # {"t": monotonic, "ports": {port: {...}}}

    def _skeleton(self) -> List[dict]:
        return [{
            "port": p.port,
            "label": p.label,
            "link_up": None,
            "speed_mbps": None,
            "expected_mbps": p.expected_mbps,
            "media": p.media,
            "description": p.description,
        } for p in self.cfg.switch_ports]

    async def _snmpget(self, oids: List[str]) -> List[Optional[int]]:
        cmd = ["snmpget", *_auth_args(self.cfg), "-t", f"{self.cfg.switch_timeout_s:g}",
               "-r", str(self.cfg.switch_retries), "-Oqve", "-m", "", self.cfg.switch_host, *oids]
        budget = self.cfg.switch_timeout_s * (self.cfg.switch_retries + 1) + 1.0
        rc, out, err = await run(cmd, budget)
        if rc != 0:
            raise RuntimeError((err.strip().splitlines() or [f"snmpget exited {rc}"])[-1][:200])
        lines = out.splitlines()
        if len(lines) != len(oids):
            raise RuntimeError(f"expected {len(oids)} values from snmpget, got {len(lines)}")
        return [_value(line) for line in lines]

    async def poll(self) -> Optional[dict]:
        cfg = self.cfg
        if not cfg.switch_enabled:
            return None
        if self._cached and time.monotonic() - self._cached_at < cfg.switch_cache_s:
            return self._cached

        ports = self._skeleton()
        oids: List[str] = []
        for p in cfg.switch_ports:
            oids += [f"{OPER_STATUS}.{p.if_index}", f"{HIGH_SPEED}.{p.if_index}"]
        try:
            values: List[Optional[int]] = []
            for i in range(0, len(oids), CHUNK):
                values += await self._snmpget(oids[i:i + CHUNK])
            for idx, port in enumerate(ports):
                status, speed = values[2 * idx], values[2 * idx + 1]
                port["link_up"] = None if status is None else status == 1
                port["speed_mbps"] = 0 if port["link_up"] is False else speed
            self._last_good_ports = ports
            result = {"reachable": True, "model": cfg.switch_model, "host": cfg.switch_host,
                      "error": None, "ports": ports}
        except RuntimeError as exc:
            # Keep the last good read on screen under the app's warning banner.
            result = {"reachable": False, "model": cfg.switch_model, "host": cfg.switch_host,
                      "error": f"SNMP: {exc}", "ports": self._last_good_ports or ports}

        self._cached, self._cached_at = result, time.monotonic()
        return result

    async def counters(self) -> dict:
        """Per-port totals since the switch booted, plus rates since the previous call."""
        cfg = self.cfg
        if not cfg.switch_enabled:
            return {"enabled": False, "ports": []}
        oids: List[str] = []
        for p in cfg.switch_ports:
            oids += [f"{oid}.{p.if_index}" for oid in COUNTERS.values()]
        try:
            values: List[Optional[int]] = []
            for i in range(0, len(oids), CHUNK - CHUNK % len(COUNTERS)):
                values += await self._snmpget(oids[i:i + CHUNK - CHUNK % len(COUNTERS)])
        except RuntimeError as exc:
            return {"enabled": True, "reachable": False, "error": f"SNMP: {exc}", "ports": []}

        now = time.monotonic()
        prev = self._prev_counters
        dt = (now - prev["t"]) if prev else 0.0
        ports, snapshot = [], {}
        n = len(COUNTERS)
        for idx, p in enumerate(cfg.switch_ports):
            row = dict(zip(COUNTERS, values[idx * n:(idx + 1) * n]))
            snapshot[p.port] = row
            entry = {"port": p.port, "label": p.label, **row,
                     "in_mbps": None, "out_mbps": None, "new_errors": None}
            old = (prev or {}).get("ports", {}).get(p.port)
            if old and dt >= 1.0:
                def rate(key):
                    a, b = old.get(key), row.get(key)
                    if a is None or b is None or b < a:     # missing or counter wrapped/reset
                        return None
                    return round((b - a) * 8 / dt / 1e6, 3)
                entry["in_mbps"], entry["out_mbps"] = rate("in_octets"), rate("out_octets")
                errs = [(row.get(k) or 0) - (old.get(k) or 0)
                        for k in ("in_errors", "out_errors", "in_discards", "out_discards")]
                entry["new_errors"] = max(0, sum(errs))
            ports.append(entry)
        self._prev_counters = {"t": now, "ports": snapshot}
        return {"enabled": True, "reachable": True, "error": None,
                "interval_s": round(dt, 1) if prev else None, "ports": ports}
