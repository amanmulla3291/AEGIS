# mgmt01 gateway contract expected by AEGIS

Base URL is whatever the operator types in **Link** (Settings). All paths below
are relative to it, so a prefixed base (`https://mgmt01.tailnet.ts.net/cluster/`)
works unchanged. Every request carries `Authorization: Bearer <token>`.

The client is deliberately forgiving: unknown fields are ignored, every optional
metric may be `null`, and a missing `hw` block or unreachable switch never fails
the screen. Add fields freely on the FastAPI side without shipping a new APK.

---

## `GET /api/v1/dashboard`

One poll fills all three dashboard tabs.

```jsonc
{
  "generated_at": "2026-12-08T11:21:04+05:30",

  "head": {
    "name": "mgmt01",
    "cpu_pct": 13.4,          // null tolerated -> rendered N/A
    "ram_pct": 34.1,
    "load_1m": 0.89,
    "disk_root_pct": 56.6,
    "uptime": "6d 4h"         // optional
  },

  "nodes": [
    {
      "name": "node03",
      "state": "DRAIN",       // raw sinfo state; trailing * and ~ are honoured
      "partition": "compute", // optional
      "cpus": "0/32/0/32",    // sinfo A/I/O/T. Alternative: cpus_alloc/_idle/_other/_total
      "memory_mb": 131072,
      "alloc_mem_mb": 0,      // optional
      "free_mem_mb": 130000,  // optional
      "load": 0.02,
      "reason": "Kernel update pending",   // "" or null when not drained
      "hw": {                 // Netdata; the whole block may be null
        "temp_c": 41.0,       // null when the node is off or has no sensor chart
        "cpu_pct": 3.2        // null tolerated
      }
    }
  ],

  "jobs": [
    {
      "job_id": 48217,        // number or string, both accepted
      "name": "md-solvate",
      "user": "ravi",
      "partition": "compute",
      "state": "RUNNING",     // RUNNING/R, PENDING/PD, CG, S all map correctly
      "runtime": "02:14:31",
      "time_limit": "12:00:00",  // optional
      "nodes": "node01",
      "node_count": 1,        // optional
      "reason": "Resources"   // shown for PENDING jobs when nodes is empty
    }
  ],

  "switch": {
    "reachable": true,
    "model": "D-Link DGS-1250-52X",
    "host": "10.10.0.2",
    "error": null,            // shown in the warning banner when reachable=false
    "ports": [
      {
        "port": "1/0/50",     // number or string
        "label": "node02",    // mapped cluster host; drives the row title
        "link_up": true,
        "speed_mbps": 1000,
        "expected_mbps": 10000,  // under-speed -> amber "10G" warning badge
        "media": "SFP+",         // optional
        "description": "rack-A"  // optional
      }
    ]
  }
}
```

### State mapping

| Gateway `state` (prefix, case-insensitive) | Pill colour |
|---|---|
| `IDLE`, `RESV`, `PLANNED`, `ONLINE` (non-Slurm hosts) | green |
| `ALLOC*`, `COMP*` | blue |
| `MIX*` | blue |
| `DRAIN*`, `DRNG`, `DRND` | amber |
| `DOWN*`, `FAIL*`, `UNK*`, `POWER_DOWN` | red |
| anything else | slate |

Trailing `*` renders a **NOT RESPONDING** chip; trailing `~` renders
**POWERED OFF** (the state WoL is for).

---

## Actions

| Method | Path | Body | Used by |
|---|---|---|---|
| `POST` | `api/v1/nodes/{name}/drain` | `{"reason": "..."}` | Drain dialog |
| `POST` | `api/v1/nodes/{name}/resume` | none | Resume confirm |
| `POST` | `api/v1/nodes/{name}/reboot` | none | Reboot confirm |
| `POST` | `api/v1/nodes/{name}/wol` | none | Wake confirm |
| `DELETE` | `api/v1/jobs/{job_id}` | none | Cancel job confirm |

Any 2xx response may carry:

```json
{ "ok": true, "message": "node03 set to DRAIN", "node": "node03", "state": "DRAIN" }
```

`message` (or FastAPI's `detail`) is shown verbatim in the Snackbar; if both are
absent the client falls back to its own wording. Non-2xx responses surface as
`HTTP <code> <reason>`, with 401/403 called out as a token problem. Every action
triggers an immediate dashboard refresh regardless of outcome.

---

## Job history (read-only, Slurm accounting)

These need `sacct` (slurmdbd) on mgmt01. They can take a few seconds on long
ranges, so the client uses a longer read timeout for them than for the dashboard.

### `GET /api/v1/jobs/history?days=7&state=FAILED&user=ravi&limit=300`

`days` 1-90 (default 7), `limit` 1-1000 (default 300). `state` is one of
`COMPLETED FAILED CANCELLED TIMEOUT OUT_OF_MEMORY NODE_FAIL RUNNING PENDING
PREEMPTED BOOT_FAIL DEADLINE REQUEUED SUSPENDED`. Newest first, one row per job
(no steps).

```jsonc
{
  "generated_at": "2026-12-18T23:40:17+0530",
  "days": 7,
  "truncated": false,        // true when more jobs matched than `limit`
  "jobs": [
    {
      "job_id": "48160_2",   // as Slurm shows it (array task ids keep the _N)
      "job_id_raw": "48163",
      "name": "scan", "user": "ravi", "account": "chem", "partition": "compute",
      "state": "CANCELLED",  // first word of sacct State
      "state_detail": "by 1001",
      "exit_code": "0:15", "exit_status": 0, "exit_signal": 15,
      "submit": "2026-12-17T13:00:00", "start": "2026-12-17T13:00:02",
      "end": "2026-12-17T13:10:00",      // null while running
      "elapsed": "00:09:58",
      "node_count": 1, "cpus": 4, "nodes": "node04"
    }
  ]
}
```

### `GET /api/v1/jobs/{job_id}`

A single job id (`48100` or `48160_2`; ranges are rejected with 400). Same fields
as a history row, plus:

```jsonc
{
  "derived_exit_code": "0:0", "time_limit": "04:00:00", "req_mem": "8G",
  "total_cpu": "23:10:00", "cpu_time": "24:00:00",
  "work_dir": "/home/ravi/md", "reason": null,
  "max_rss_mb": 2560.0,       // peak over all steps; null if not recorded
  "steps": [ { "step": "batch", "state": "COMPLETED", "elapsed": "01:30:00",
               "max_rss": "1834524K", "max_rss_mb": 1791.5, "total_cpu": "00:01:00",
               "cpu_time": "12:00:00", "nodes": "node01", "exit_code": "0:0", ... } ]
}
```

404 when accounting has no such job.

### `GET /api/v1/jobs/{job_id}/output?stream=out|err&max_kb=256`

`max_kb` 1-1024. Returns the **end** of the file:

```json
{ "job_id": "48100", "stream": "out", "path": "/home/ravi/md/slurm-48100.out",
  "size": 26, "truncated": false, "text": "step 1 ok\nstep 2 ok\nDone.\n" }
```

502 with a readable `detail` when the file is missing, on a node's local disk, or
the job belongs to a system account.

---

## Monitoring (read-only)

### `GET /api/v1/alerts`

Active problems, most severe first. `id` is stable while the problem lasts, so the
app notifies only for ids it has not seen; `since` is when the gateway first saw it.

```jsonc
{
  "generated_at": "2026-12-21T13:40:00+0530",
  "counts": {"critical": 2, "warning": 3, "info": 1},
  "alerts": [
    {"id": "port-down:1/0/7", "severity": "critical", "kind": "switch",
     "title": "Switch port 1/0/7 (node04) link down", "detail": "", "target": "node04",
     "since": "2026-12-21T13:31:02+0530"}
  ]
}
```

`kind` is one of `node` (down/drain), `temperature`, `switch` (link down, slower than
expected, SNMP unreachable), `netdata` (raised Netdata alarms on mgmt01 or a node),
`job` (failed/timeout/OOM/node-fail jobs, severity `info`), `health` (failing checks).

### `GET /api/v1/health`

```jsonc
{"generated_at": "...", "ok": false, "failing": 1, "checks": [
  {"id": "service:slurmdbd", "group": "services", "label": "slurmdbd", "ok": false, "detail": "inactive"},
  {"id": "time:chrony", "group": "time", "label": "Clock sync (chrony)", "ok": true,
   "detail": "leap Normal, offset 0.0 ms slow, source 192.168.2.1"},
  {"id": "backup", "group": "backup", "label": "Backup (borg-backup.service)", "ok": null, "detail": "..."}
]}
```

`ok` is `true`, `false`, or `null` (could not tell). Groups: `services`, `time`,
`storage`, `backup`, `slurm`, `monitoring`, `network`. Cached 30 s on the gateway.

### `GET /api/v1/audit?limit=200&action=drain`

```json
{"entries": [{"ts": "2026-12-21T13:02:11+0530", "who": "aman@github (100.82.232.119)",
  "action": "drain", "target": "node02", "ok": true, "detail": "Fan noise"}]}
```

Actions: `drain resume reboot wol cancel output`. Newest first.

### `GET /api/v1/nodes/{name}/detail?minutes=60`

`minutes` 5-1440. Series are `[unix_seconds, value]`, oldest first, about 120 points.

```jsonc
{"name": "node01", "minutes": 60, "telemetry": true,
 "series": {"cpu_pct": [[1766300000, 12.5], ...], "ram_pct": [...], "load": [...],
            "temp_c": [...], "net_in_kbps": [...], "net_out_kbps": [...]},
 "smart": [{"chart": "smartctl.device_sda_type_sat_smart_status", "context": "smartctl.device_smart_status",
            "family": "sda", "units": "status", "values": {"passed": 1, "failed": 0}}],
 "alarms": [{"host": "node01", "name": "disk_space_usage", "status": "CRITICAL",
             "summary": "Disk / space usage", "value": "97%", "chart": "disk_space._", "since": 1766000100}]}
```

`telemetry: false` (and empty series) when no Netdata answers for the node.

### `GET /api/v1/switch/counters`

Totals since the switch booted; rates are since the previous call to this endpoint
(null on the first call or after a counter reset).

```json
{"enabled": true, "reachable": true, "error": null, "interval_s": 5.0, "ports": [
  {"port": "1/0/4", "label": "node01", "in_octets": 81234567890, "out_octets": 4123456789,
   "in_errors": 0, "out_errors": 0, "in_discards": 0, "out_discards": 0,
   "in_mbps": 101.2, "out_mbps": 48.0, "new_errors": 0}]}
```
