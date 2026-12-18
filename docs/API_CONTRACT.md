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
