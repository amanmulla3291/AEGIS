"""Human-readable summary of a dashboard JSON on stdin (used by `aegisctl check`)."""
import json
import sys


def main() -> int:
    d = json.load(sys.stdin)
    h = d.get("head") or {}
    print("head  {}: cpu {}%  ram {}%  load {}  disk {}%  up {}".format(
        h.get("name"), h.get("cpu_pct"), h.get("ram_pct"), h.get("load_1m"),
        h.get("disk_root_pct"), h.get("uptime")))
    for n in d.get("nodes", []):
        hw = n.get("hw") or {}
        line = "node  {:<10} {:<12} cpus {:<12} temp {}  cpu% {}  netdata={}".format(
            n["name"], n.get("state", "?"), n.get("cpus") or "-",
            hw.get("temp_c"), hw.get("cpu_pct"), n.get("telemetry_source"))
        if n.get("reason"):
            line += "  reason: " + n["reason"]
        print(line)
    print("jobs  {} in squeue".format(len(d.get("jobs", []))))
    s = d.get("switch")
    if s is None:
        print("switch disabled in config")
    else:
        print("switch reachable={}  {}".format(s.get("reachable"), s.get("error") or ""))
        for p in s.get("ports", []):
            print("      {:<8} {:<8} up={} speed={}/{}".format(
                p["port"], str(p.get("label")), p.get("link_up"),
                p.get("speed_mbps"), p.get("expected_mbps")))
    return 0


if __name__ == "__main__":
    sys.exit(main())
