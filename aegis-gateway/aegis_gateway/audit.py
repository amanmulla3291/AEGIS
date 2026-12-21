"""Who did what: one JSON line per action, served newest-first by GET /api/v1/audit.

Kept beside the journal (which still gets the same lines) so the app can show it
without journal access. The file is rotated once at MAX_BYTES (one old copy kept).
"""
import json
import logging
import os
import threading
import time
from typing import List, Optional

log = logging.getLogger("aegis.audit")
MAX_BYTES = 2 * 1024 * 1024


class Audit:
    def __init__(self, path: str):
        self.path = path
        self._lock = threading.Lock()
        self._warned = False

    def record(self, who: str, action: str, target: str, ok: bool, detail: str = "") -> None:
        entry = {
            "ts": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
            "who": who,
            "action": action,
            "target": target,
            "ok": ok,
            "detail": (detail or "")[:300],
        }
        line = json.dumps(entry, ensure_ascii=False) + "\n"
        with self._lock:
            try:
                if os.path.exists(self.path) and os.path.getsize(self.path) > MAX_BYTES:
                    os.replace(self.path, self.path + ".1")
                with open(self.path, "a", encoding="utf-8") as fh:
                    fh.write(line)
            except OSError as exc:
                if not self._warned:   # e.g. /var/lib/aegis missing on an old unit file
                    log.warning("cannot write audit log %s: %s", self.path, exc)
                    self._warned = True

    def read(self, limit: int, action: Optional[str] = None) -> List[dict]:
        out: List[dict] = []
        for path in (self.path, self.path + ".1"):
            try:
                with open(path, "r", encoding="utf-8") as fh:
                    lines = fh.readlines()
            except OSError:
                continue
            for line in reversed(lines):
                try:
                    entry = json.loads(line)
                except ValueError:
                    continue
                if action and entry.get("action") != action:
                    continue
                out.append(entry)
                if len(out) >= limit:
                    return out
        return out
