"""Configuration: /etc/aegis/config.yaml plus the token file."""
import os
import re
import socket
from dataclasses import dataclass, field
from typing import Any, Dict, List, Optional

import yaml

MAC_RE = re.compile(r"^([0-9a-fA-F]{2}[:-]){5}[0-9a-fA-F]{2}$")
NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,62}$")


class ConfigError(Exception):
    pass


@dataclass
class NodeCfg:
    name: str
    mac: Optional[str] = None
    address: Optional[str] = None        # IP/DNS for direct Netdata + reachability probe
    netdata_host: Optional[str] = None   # child name as the Netdata parent knows it
    partition: Optional[str] = None      # label for non-Slurm hosts (e.g. "login")

    @property
    def target(self) -> str:
        return self.address or self.name


@dataclass
class PortCfg:
    port: str
    if_index: int
    label: Optional[str] = None
    expected_mbps: Optional[int] = None
    media: Optional[str] = None
    description: Optional[str] = None


@dataclass
class Config:
    listen_host: str = "127.0.0.1"
    listen_port: int = 8000
    token: str = ""
    head_name: str = field(default_factory=lambda: socket.gethostname().split(".")[0])
    cache_s: float = 1.0
    log_level: str = "info"

    nodes: List[NodeCfg] = field(default_factory=list)
    probe_port: int = 22

    slurm_bin_dir: str = ""
    slurm_timeout_s: float = 3.0

    action_command: List[str] = field(
        default_factory=lambda: ["sudo", "-n", "/usr/local/sbin/aegis-action"]
    )
    action_timeout_s: float = 20.0

    netdata_url: str = "http://127.0.0.1:19999"
    netdata_mode: str = "auto"           # auto | parent | direct | off
    netdata_direct_port: int = 19999
    netdata_timeout_s: float = 1.5

    wol_broadcast: str = "255.255.255.255"
    wol_port: int = 9
    wol_source_ip: str = ""

    switch_enabled: bool = False
    switch_host: str = ""
    switch_model: str = "D-Link DGS-1250-52X"
    switch_snmp_version: str = "2c"
    switch_community: str = "public"
    switch_v3: Dict[str, str] = field(default_factory=dict)
    switch_timeout_s: float = 1.0
    switch_retries: int = 1
    switch_cache_s: float = 5.0
    switch_ports: List[PortCfg] = field(default_factory=list)

    def node(self, name: str) -> Optional[NodeCfg]:
        for n in self.nodes:
            if n.name == name:
                return n
        return None

    def slurm_cmd(self, tool: str) -> str:
        return os.path.join(self.slurm_bin_dir, tool) if self.slurm_bin_dir else tool


def _get(d: Dict[str, Any], key: str, default: Any) -> Any:
    value = d.get(key, default) if isinstance(d, dict) else default
    return default if value is None else value


def _read_token(raw: Dict[str, Any], base_dir: str) -> str:
    env = os.environ.get("AEGIS_TOKEN", "").strip()
    if env:
        return env
    inline = str(raw.get("token") or "").strip()
    if inline:
        return inline
    path = str(raw.get("token_file") or "/etc/aegis/token")
    if not os.path.isabs(path):
        path = os.path.join(base_dir, path)
    try:
        with open(path, "r", encoding="utf-8") as fh:
            token = fh.read().strip()
    except OSError as exc:
        raise ConfigError(f"cannot read token file {path}: {exc}") from exc
    if len(token) < 16:
        raise ConfigError(f"token in {path} is shorter than 16 characters")
    return token


def load_config(path: str) -> Config:
    try:
        with open(path, "r", encoding="utf-8") as fh:
            raw = yaml.safe_load(fh) or {}
    except OSError as exc:
        raise ConfigError(f"cannot read {path}: {exc}") from exc
    except yaml.YAMLError as exc:
        raise ConfigError(f"{path} is not valid YAML: {exc}") from exc

    cfg = Config()
    base_dir = os.path.dirname(os.path.abspath(path))

    listen = _get(raw, "listen", {})
    cfg.listen_host = str(_get(listen, "host", cfg.listen_host))
    cfg.listen_port = int(_get(listen, "port", cfg.listen_port))
    cfg.token = _read_token(raw, base_dir)
    cfg.head_name = str(_get(raw, "head_name", cfg.head_name))
    cfg.cache_s = float(_get(raw, "cache_s", cfg.cache_s))
    cfg.log_level = str(_get(raw, "log_level", cfg.log_level))
    cfg.probe_port = int(_get(raw, "probe_port", cfg.probe_port))

    for name, spec in (_get(raw, "nodes", {}) or {}).items():
        name = str(name)
        if not NAME_RE.match(name):
            raise ConfigError(f"node name {name!r} is not a valid hostname")
        spec = spec or {}
        mac = str(spec.get("mac") or "").strip() or None
        if mac and not MAC_RE.match(mac):
            raise ConfigError(f"node {name}: mac {mac!r} is not aa:bb:cc:dd:ee:ff")
        cfg.nodes.append(NodeCfg(
            name=name,
            mac=mac,
            address=str(spec.get("address") or "").strip() or None,
            netdata_host=str(spec.get("netdata_host") or "").strip() or None,
            partition=str(spec.get("partition") or "").strip() or None,
        ))

    slurm = _get(raw, "slurm", {})
    cfg.slurm_bin_dir = str(_get(slurm, "bin_dir", ""))
    cfg.slurm_timeout_s = float(_get(slurm, "timeout_s", cfg.slurm_timeout_s))

    actions = _get(raw, "actions", {})
    cmd = _get(actions, "command", cfg.action_command)
    if isinstance(cmd, str):
        cmd = cmd.split()
    cfg.action_command = [str(c) for c in cmd]
    cfg.action_timeout_s = float(_get(actions, "timeout_s", cfg.action_timeout_s))

    nd = _get(raw, "netdata", {})
    cfg.netdata_url = str(_get(nd, "url", cfg.netdata_url)).rstrip("/")
    cfg.netdata_mode = str(_get(nd, "mode", cfg.netdata_mode)).lower()
    if cfg.netdata_mode not in ("auto", "parent", "direct", "off"):
        raise ConfigError("netdata.mode must be auto, parent, direct or off")
    cfg.netdata_direct_port = int(_get(nd, "direct_port", cfg.netdata_direct_port))
    cfg.netdata_timeout_s = float(_get(nd, "timeout_s", cfg.netdata_timeout_s))

    wol = _get(raw, "wol", {})
    cfg.wol_broadcast = str(_get(wol, "broadcast", cfg.wol_broadcast))
    cfg.wol_port = int(_get(wol, "port", cfg.wol_port))
    cfg.wol_source_ip = str(_get(wol, "source_ip", ""))

    sw = _get(raw, "switch", {})
    cfg.switch_enabled = bool(_get(sw, "enabled", False))
    cfg.switch_host = str(_get(sw, "host", ""))
    cfg.switch_model = str(_get(sw, "model", cfg.switch_model))
    cfg.switch_snmp_version = str(_get(sw, "snmp_version", "2c"))
    cfg.switch_community = str(_get(sw, "community", "public"))
    cfg.switch_v3 = {str(k): str(v) for k, v in (_get(sw, "v3", {}) or {}).items()}
    cfg.switch_timeout_s = float(_get(sw, "timeout_s", cfg.switch_timeout_s))
    cfg.switch_retries = int(_get(sw, "retries", cfg.switch_retries))
    cfg.switch_cache_s = float(_get(sw, "cache_s", cfg.switch_cache_s))
    for p in _get(sw, "ports", []) or []:
        try:
            cfg.switch_ports.append(PortCfg(
                port=str(p["port"]),
                if_index=int(p["if_index"]),
                label=(str(p["label"]) if p.get("label") else None),
                expected_mbps=(int(p["expected_mbps"]) if p.get("expected_mbps") else None),
                media=(str(p["media"]) if p.get("media") else None),
                description=(str(p["description"]) if p.get("description") else None),
            ))
        except (KeyError, TypeError, ValueError) as exc:
            raise ConfigError(f"switch.ports entry {p!r} needs port and if_index: {exc}")
    if cfg.switch_enabled and not cfg.switch_host:
        raise ConfigError("switch.enabled is true but switch.host is empty")

    return cfg
