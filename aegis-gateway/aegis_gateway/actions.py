"""Admin actions. Everything privileged goes through one root-owned wrapper
(/usr/local/sbin/aegis-action) via a single sudoers rule; WoL needs no root."""
import re
import socket
from typing import List, Tuple

from .config import Config
from .proc import run

JOB_ID_RE = re.compile(r"^[0-9]+(_([0-9]+|\[[0-9,%-]+\]))?$")
REASON_STRIP = re.compile(r"[^A-Za-z0-9 _.,:;()/@#+-]")


def clean_reason(reason: str) -> str:
    reason = REASON_STRIP.sub("", reason or "").strip()
    return " ".join(reason.split())[:120] or "Drained from AEGIS"


async def run_privileged(cfg: Config, args: List[str]) -> Tuple[bool, str]:
    rc, out, err = await run([*cfg.action_command, *args], cfg.action_timeout_s)
    text = (err.strip() or out.strip())
    if rc == 0:
        return True, out.strip()
    if "a password is required" in text or "not allowed to execute" in text:
        text = "sudo refused - is /etc/sudoers.d/aegis installed?"
    return False, (text or f"exit {rc}")[:300]


def magic_packet(mac: str) -> bytes:
    hexmac = mac.replace(":", "").replace("-", "")
    return b"\xff" * 6 + bytes.fromhex(hexmac) * 16


def send_wol(cfg: Config, mac: str) -> None:
    packet = magic_packet(mac)
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        if cfg.wol_source_ip:
            sock.bind((cfg.wol_source_ip, 0))
        for _ in range(3):  # UDP is fire-and-forget; NICs ignore duplicates
            sock.sendto(packet, (cfg.wol_broadcast, cfg.wol_port))


SINGLE_JOB_RE = re.compile(r"^[0-9]+(_[0-9]+)?$")


async def read_output(cfg: Config, job_id: str, stream: str, max_bytes: int) -> Tuple[bool, dict]:
    """The wrapper finds the file from Slurm accounting and reads it as the job's owner.
    Its stdout is one header line 'path<TAB>size' followed by the last max_bytes bytes."""
    rc, out, err = await run([*cfg.action_command, "output", job_id, stream, str(max_bytes)],
                             cfg.action_timeout_s)
    if rc != 0:
        text = err.strip() or out.strip()
        if "a password is required" in text or "not allowed to execute" in text:
            text = "sudo refused - is /etc/sudoers.d/aegis installed?"
        return False, {"detail": (text or f"exit {rc}")[:300]}
    header, _, body = out.partition("\n")
    path, _, size = header.partition("\t")
    size_i = int(size) if size.strip().isdigit() else None
    return True, {
        "job_id": job_id,
        "stream": stream,
        "path": path,
        "size": size_i,
        "truncated": size_i is not None and size_i > max_bytes,
        "text": body,
    }
