"""mgmt01's own vitals for the head-node card."""
import os
import time

import psutil

psutil.cpu_percent(interval=None)  # prime: the first call always returns 0.0


def head_metrics(name: str) -> dict:
    try:
        load_1m = round(os.getloadavg()[0], 2)
    except OSError:
        load_1m = None
    try:
        disk = round(psutil.disk_usage("/").percent, 1)
    except OSError:
        disk = None
    try:
        up_s = max(0, int(time.time() - psutil.boot_time()))
    except (OSError, RuntimeError):
        up_s = None
    return {
        "name": name,
        "cpu_pct": round(psutil.cpu_percent(interval=None), 1),
        "ram_pct": round(psutil.virtual_memory().percent, 1),
        "load_1m": load_1m,
        "disk_root_pct": disk,
        "uptime": _fmt_uptime(up_s),
    }


def _fmt_uptime(seconds):
    if seconds is None:
        return None
    days, rem = divmod(seconds, 86400)
    hours, rem = divmod(rem, 3600)
    return f"{days}d {hours}h" if days else f"{hours}h {rem // 60}m"
