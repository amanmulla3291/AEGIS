# AEGIS gateway — connecting the cluster to the app

The AEGIS app never talks to Slurm, Netdata or the switch directly. It polls one
small HTTP service on **mgmt01** — this gateway — over your Tailscale network.

```
 Phone: AEGIS + Tailscale app
   │  HTTPS over the tailnet (WireGuard)
   ▼
 mgmt01: tailscale serve :443  ──►  aegis-gateway 127.0.0.1:8000   (user: aegis)
                                      ├─ sinfo / squeue            nodes, queue
                                      ├─ Netdata :19999            node temp + CPU
                                      ├─ snmpget ► DGS-1250-52X    link state, speed
                                      ├─ psutil                    mgmt01 head card
                                      ├─ UDP broadcast             Wake-on-LAN
                                      └─ sudo aegis-action         drain/resume/reboot/scancel
```

Nothing listens on a public interface. The gateway binds to localhost, Tailscale
terminates HTTPS with a real certificate, and every call needs the Bearer token.

---

## Step 1 — Copy this folder to mgmt01 and run preflight

```bash
ssh mgmt01
git clone https://github.com/amanmulla3291/AEGIS.git && cd AEGIS/aegis-gateway
# no Internet on mgmt01? clone on your computer, then: scp -r AEGIS/aegis-gateway mgmt01:
sudo ./preflight.sh <switch-ip> <community>    # read-only; switch args optional
```

Preflight checks every dependency and ends with a starter `nodes:` block filled with
whatever MACs mgmt01 can already see. Fix anything marked ✗ using Step 2, then
continue. Items marked ! are optional features that will show `N/A` until fixed.

## Step 2 — Fix what preflight flagged

**Tailscale on mgmt01** (required)
```bash
curl -fsSL https://tailscale.com/install.sh | sh
sudo tailscale up
```
Then in the Tailscale admin console › **DNS**, turn on **MagicDNS** and
**HTTPS Certificates**. That gives mgmt01 a name like `mgmt01.tail1234.ts.net`
with a trusted certificate.

**Python 3.9+** (required). Rocky/RHEL 8: `sudo dnf install python3.11`.
Ubuntu/Debian: `sudo apt install python3 python3-venv`.

**net-snmp tools** (for the Fabric tab): `sudo dnf install net-snmp-utils` or
`sudo apt install snmp`.

**SNMP on the DGS-1250-52X** (for the Fabric tab). In the switch's web UI, enable
SNMP and add a **read-only** community. The menu is under Management › SNMP on most
firmware, but labels vary. SNMPv3 is supported too (see `switch.v3` in the config).
Then `sudo ./preflight.sh <switch-ip> <community>` prints the `ifIndex → port` map
you need for `switch.ports`.

**Netdata on the compute nodes** (for temperature and CPU on node cards). Netdata on
mgmt01 alone only knows mgmt01. Either run Netdata on each node (the gateway queries
`node:19999` directly), or — tidier — stream nodes into mgmt01 as the parent:

```bash
# on mgmt01 (parent)
uuidgen                                            # -> API key, e.g. 5f1c...
sudo /etc/netdata/edit-config stream.conf
#   [5f1c...]
#       enabled = yes
#       allow from = 10.10.*          # your cluster LAN
sudo systemctl restart netdata

# on each node (child)
wget -O /tmp/netdata-kickstart.sh https://get.netdata.cloud/kickstart.sh
sh /tmp/netdata-kickstart.sh --stable-channel --disable-telemetry
sudo /etc/netdata/edit-config stream.conf
#   [stream]
#       enabled = yes
#       destination = mgmt01:19999
#       api key = 5f1c...
sudo systemctl restart netdata
```
If a node's temperature stays `N/A`, install `lm-sensors` on it and run `sensors` once.
The gateway picks up children automatically within a minute; no restart needed.

**Root SSH from mgmt01 to nodes** (for Reboot). The default reboot method runs
`ssh root@node 'systemctl --no-block reboot'` as root on mgmt01, which most Beowulf
setups already allow. If yours doesn't, either copy root's key
(`sudo ssh-copy-id root@node01`) or switch to Slurm's own reboot by setting
`REBOOT_METHOD=scontrol` in `/etc/aegis/action.conf`; that needs `RebootProgram` in
`slurm.conf` and waits for the node to go idle.

**Wake-on-LAN** (for Wake). Enable WoL in each node's BIOS and on its NIC:
`sudo ethtool -s <nic> wol g` (make it persistent with your network manager). Record
each node's MAC for the config; `ssh node01 ip link` shows it if preflight couldn't.

## Step 3 — Install

```bash
sudo ./install.sh
```
This creates the `aegis` system user, puts the code in `/opt/aegis-gateway` with its
own virtualenv, writes `/etc/aegis/config.yaml` and a random token, installs the
root wrapper and its single sudoers rule, and starts the `aegis-gateway` service.
It ends by printing the **Bearer token**. Re-running it upgrades the code and never
overwrites your config or token.

## Step 4 — Configure

```bash
sudo nano /etc/aegis/config.yaml
```
- `nodes:` paste preflight's starter block. Add `mac:` for each compute node, keep
  `login01/login02` with `partition: login`. List order is the order on screen.
- `wol.broadcast:` your cluster LAN broadcast (preflight lists candidates, e.g.
  `10.10.0.255`) rather than `255.255.255.255`.
- `switch:` set `enabled: true`, the switch IP, community, and correct each
  `if_index` from preflight's map. `expected_mbps: 10000` on the SFP+ ports is what
  makes a 10G link running at 1G light up amber.

Then:
```bash
sudo aegisctl apply      # rebuild the action allowlist, restart, run a full check
```
`aegisctl check` prints what the phone will see: head vitals, each node's state and
which Netdata path it used, queue size, and every switch port.

## Step 5 — Expose it on the tailnet

```bash
sudo tailscale serve --bg 8000
aegisctl url             # -> https://mgmt01.<tailnet>.ts.net/
```
`--bg` survives reboots. The first HTTPS request can take a few seconds while
Tailscale fetches the certificate.

*Without HTTPS certificates:* set `listen.host` to mgmt01's `tailscale ip -4`
address, `sudo aegisctl apply`, and use `http://100.x.y.z:8000/` in the app. The app
allows plain HTTP only to 100.64.0.0/10 addresses. If a firewall is on, open the port
on the Tailscale interface only:
`sudo firewall-cmd --permanent --zone=trusted --add-interface=tailscale0 && sudo firewall-cmd --reload`
or `sudo ufw allow in on tailscale0 to any port 8000 proto tcp`.

## Step 6 — Connect the phone

1. Install the **Tailscale** app on the phone and sign in to the same tailnet.
   If your tailnet uses access rules, allow the phone's user to reach mgmt01 on 443
   (or 8000 for the HTTP option).
2. Open **AEGIS** › **Link** tab.
3. Base URL: the output of `aegisctl url`. Bearer token: `sudo aegisctl token`.
4. **Test connection** should report `HTTP 200 OK - N node(s), M job(s)`. Then **Save**.

The badge in the top bar turns **LINKED** and the Nodes tab fills on the next poll.

---

## Checking it works

| In the app | Expect |
|---|---|
| Nodes | mgmt01 card with live CPU/RAM/disk; one card per node with Slurm state |
| Node card temp / CPU | Numbers where Netdata reaches the node, `N/A` elsewhere |
| Drain → Resume | State goes DRAINING/DRAINED, then IDLE, within one poll |
| Queue | Same jobs as `squeue`; Cancel removes one |
| Fabric | Every mapped port; amber `↓10G` on any SFP+ link negotiated at 1G |
| Airplane mode | LINK DOWN with a timeout message; recovers by itself |

Every action is logged with the tailnet user who made it (via `tailscale serve`), plus failed token attempts: `aegisctl logs`.

## Troubleshooting

| Symptom | Cause / fix |
|---|---|
| Test connection: *Host not found* | Phone's Tailscale is off, or MagicDNS is disabled — use the 100.x URL |
| Test connection: *HTTP 401* | Token mismatch — paste `sudo aegisctl token` again |
| Test connection: *Timed out* | `tailscale serve status` on mgmt01; `systemctl status aegis-gateway` |
| An action shows *HTTP 502* | The app shows only the status; the reason is in `aegisctl logs` |
| Drain/Resume fails on login nodes | Expected — Slurm doesn't schedule them; only Reboot applies |
| Every node `UNKNOWN`, reason "Slurm unavailable" | `sudo -u aegis sinfo` fails: set `slurm.bin_dir`; if slurmctld runs on another host, the `aegis` user must exist there too |
| Queue shows only some jobs | `PrivateData=jobs` in slurm.conf hides other users' jobs from `aegis` |
| Node DOWN after Reboot | Slurm's "unexpectedly rebooted" — tap Resume, or set `ReturnToService=2` |
| Fabric banner "SNMP: Timeout" | Community, switch ACL, or `switch.host`; ports show the last good read meanwhile |
| Wake does nothing | WoL off in BIOS/NIC, wrong MAC, or wrong `wol.broadcast` for the LAN |

## Job history and output

The app's History view uses three read-only endpoints (see `docs/API_CONTRACT.md`):
`/api/v1/jobs/history`, `/api/v1/jobs/{id}` and `/api/v1/jobs/{id}/output`. They need
Slurm accounting (slurmdbd); preflight reports whether `sacct` answers.

**Output files.** The gateway never chooses a path. `aegis-action output` asks `sacct`
for the job's owner, `WorkDir` and `StdOut`/`StdErr`, expands the sbatch patterns
(`%j %A %a %u %x %N`), and reads the last 256 KiB **as the job's owner** with `runuser`.
Jobs owned by root or other system accounts (uid < 1000) are refused. Files on a
node's local disk are not visible from mgmt01 and show as "cannot read".

If the nodes mount shared storage at a different path from mgmt01 (for example
`/projects` on the nodes is `/srv/projects` on mgmt01), map it in
`/etc/aegis/action.conf`:

```
PATH_MAP=/projects:/srv/projects
```

Each output read is logged with the caller's tailnet login (`aegisctl logs`).

## Alerts, health, audit

- `GET /api/v1/alerts` combines node states, CPU temperature, switch links, raised
  Netdata alarms (mgmt01 and every node), recently failed jobs and failing health
  checks. The app checks it in the background and notifies about new alert ids.
- `GET /api/v1/health` runs unprivileged checks on mgmt01: the systemd services in
  `health.services`, chrony, NFS exports, disk space, and the last run of
  `health.backup_unit` (set it to your Borg unit, e.g. `borg-backup.service`).
- `GET /api/v1/audit` returns every drain/resume/reboot/wake/cancel/output-read with
  the caller's tailnet login, from `/var/lib/aegis/audit.jsonl`.
- `GET /api/v1/nodes/{name}/detail` and `GET /api/v1/switch/counters` feed the node
  charts and the Fabric traffic/error view.

Thresholds and the check list are under `alerts:` and `health:` in `config.yaml`
(see `config.example.yaml`); the defaults work without them.

## What runs with which rights

- `aegis-gateway` runs as the unprivileged `aegis` user and only reads: sinfo,
  squeue, Netdata, SNMP, /proc.
- Its only privileged path is `sudo /usr/local/sbin/aegis-action`. That root-owned
  script checks every argument by itself: node names must be listed in
  `/etc/aegis/action-nodes`, job ids must look like Slurm ids, and drain reasons are
  stripped to safe characters. So a compromised gateway still cannot run arbitrary
  commands as root.
- `/etc/aegis/action.conf` is parsed, never sourced. The token file is `0640 root:aegis`.
  The API docs endpoints are disabled.

## Files

```
preflight.sh            read-only readiness report + starter config
install.sh              idempotent installer / upgrader
aegisctl                check | apply | allowlist | token | url | logs
config.example.yaml     copied to /etc/aegis/config.yaml on first install
aegis_gateway/          the service (FastAPI)
system/                 aegis-action wrapper, sudoers rule, systemd unit, action.conf
tests/e2e.py            end-to-end test against fake Slurm/Netdata/SNMP/SSH
```

## Uninstall

```bash
sudo tailscale serve --https=443 off
sudo systemctl disable --now aegis-gateway
sudo rm -rf /opt/aegis-gateway /etc/aegis /etc/sudoers.d/aegis \
  /usr/local/sbin/aegis-action /usr/local/sbin/aegisctl /etc/systemd/system/aegis-gateway.service
sudo userdel aegis && sudo systemctl daemon-reload
```
