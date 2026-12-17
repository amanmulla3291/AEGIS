"""Fake Netdata: a parent on --parent-port that mirrors node01/node02, and a
standalone agent on --direct-port (answers for any /api/v1/allmetrics)."""
import argparse
import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


def allmetrics(cpu_user, temp, sensor_style):
    charts = {
        "system.cpu": {"name": "system.cpu", "family": "cpu", "context": "system.cpu",
                       "units": "percentage", "dimensions": {
                           "user": {"name": "user", "value": cpu_user},
                           "system": {"name": "system", "value": 3.0},
                           "iowait": {"name": "iowait", "value": 0.5},
                           "idle": {"name": "idle", "value": 100 - cpu_user - 3.5}}},
        "system.load": {"name": "system.load", "context": "system.load", "units": "load",
                        "dimensions": {"load1": {"name": "load1", "value": 1.25}}},
        "system.ram": {"name": "system.ram", "context": "system.ram", "units": "MiB",
                       "dimensions": {"free": {"name": "free", "value": 40000.0},
                                      "used": {"name": "used", "value": 20000.0},
                                      "cached": {"name": "cached", "value": 5000.0},
                                      "buffers": {"name": "buffers", "value": 536.0}}},
        # A board sensor that must lose to the CPU package reading
        "sensors.acpitz-acpi-0_temperature": {
            "name": "sensors.acpitz", "family": "acpitz", "context": "sensors.temperature",
            "units": "Celsius", "dimensions": {"temp1": {"name": "temp1", "value": 27.8}}},
        # Alarm-state chart that must be ignored (units are not Celsius)
        "sensors.chip_coretemp_alarm": {
            "name": "x", "context": "sensors.chip_sensor_temperature_alarm", "units": "status",
            "dimensions": {"clear": {"name": "clear", "value": 1}}},
    }
    if sensor_style == "godotd":
        charts["sensors.chip_coretemp-isa-0000_sensor_package_id_0_temperature"] = {
            "name": "pkg", "family": "temperature", "context": "sensors.chip_sensor_temperature",
            "units": "Celsius", "dimensions": {"input": {"name": "input", "value": temp},
                                                "crit": {"name": "crit", "value": 100.0}}}
    else:
        charts["sensors.coretemp-isa-0000_temperature"] = {
            "name": "coretemp", "family": "coretemp-isa-0000", "context": "sensors.temperature",
            "units": "Celsius", "dimensions": {"temp1": {"name": "Package id 0", "value": temp},
                                                "temp2": {"name": "Core 0", "value": temp - 3}}}
    return charts


PARENT = {"node01": allmetrics(88.0, 71.4, "godotd"), "node02": allmetrics(49.0, 63.0, "python")}


def handler(role):
    class H(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def send(self, code, obj):
            body = json.dumps(obj).encode()
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self):
            path = self.path.split("?")[0]
            if role == "parent":
                if path == "/api/v1/info":
                    return self.send(200, {"version": "v2.4.0-fake",
                                           "mirrored_hosts": ["mgmt01-test", "node01", "node02.cluster.local"]})
                if path.startswith("/host/") and path.endswith("/api/v1/allmetrics"):
                    host = path.split("/")[2].split(".")[0]
                    if host in PARENT:
                        return self.send(200, PARENT[host])
                    return self.send(404, {"error": "no such host"})
                return self.send(404, {})
            if path == "/api/v1/allmetrics":          # direct agent, v1 "removed"
                return self.send(404, {})
            if path == "/api/v3/allmetrics":
                return self.send(200, allmetrics(5.0, 44.0, "python"))
            return self.send(404, {})
    return H


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--parent-port", type=int, default=29999)
    ap.add_argument("--direct-port", type=int, default=29998)
    a = ap.parse_args()
    for role, port in (("parent", a.parent_port), ("direct", a.direct_port)):
        srv = ThreadingHTTPServer(("127.0.0.1", port), handler(role))
        threading.Thread(target=srv.serve_forever, daemon=True).start()
    print("fake netdata up", flush=True)
    threading.Event().wait()
