# AEGIS — Bastion Cluster Command

Android client for the **Beowulf Bastion** cluster: a phone-sized command deck
for `mgmt01`, Slurm and the D-Link fabric, talking to the FastAPI gateway over
Tailscale.

> **On the name.** The handover plan asked for something Avengers-flavoured.
> Marvel's names and marks are theirs, so this ships as **AEGIS** — the mythic
> shield the Avengers' own naming borrowed from — with original artwork. Rename
> freely in `res/values/strings.xml` and `applicationId`.

The launcher icon is an original hex shield enclosing a six-node constellation
wired to a glowing head node: the bastion around the cluster, `mgmt01` at the
centre. It is a pure vector adaptive icon with a monochrome layer for themed
icons; there are no raster assets to regenerate.

---

## 1. Build it

```bash
# Android Studio: File -> Open -> this folder, then Run.
# Command line (generate the wrapper once, this repo ships only the properties):
gradle wrapper --gradle-version 8.14.3
./gradlew assembleDebug
```

Requirements: JDK 17, Android SDK 36, AGP 8.13 / Kotlin 2.2 (pinned in
`gradle/libs.versions.toml`). `minSdk` is 26, so the adaptive icon needs no
legacy PNG fallbacks.

Bake in a default gateway at build time instead of typing it on the phone:

```bash
./gradlew assembleDebug -PdefaultBaseUrl=http://100.64.0.1:8000/
```

### The gateway on mgmt01

The service the app talks to lives in [`aegis-gateway/`](aegis-gateway/). It reads
Slurm, Netdata and the switch (SNMP) on `mgmt01` and serves the contract in
`docs/API_CONTRACT.md` over Tailscale. Setup is in
[`aegis-gateway/README.md`](aegis-gateway/README.md).

### Try it without the cluster

```bash
python3 tools/mock_gateway.py --port 8000 --token devtoken
```

Stdlib only — no FastAPI needed. It serves the real contract and mutates state,
so drain, resume, reboot, WoL and scancel visibly take effect. Point the app at
`http://10.0.2.2:8000/` from an emulator (that is the host loopback) or at your
laptop's LAN address from a physical device, token `devtoken`. `node02` is
deliberately wired at 1G on a 10G SFP+ port and `node04` is powered off, so the
amber under-speed badge and the `N/A` telemetry paths are both exercised.

## 2. Where things live

```
com.aegis.bastion/
├── MainActivity.kt          tabs, top bar, snackbar, lifecycle-aware poll loop
├── AegisApp.kt              manual DI (no Hilt; the app is too small to need it)
├── data/
│   ├── ClusterApi.kt        Retrofit surface for the gateway
│   ├── ClusterRepository.kt OkHttp (5s connect/read), auth, error classification
│   ├── ApiResult.kt         Success / HttpError / NetworkError / ConfigError
│   └── TokenStore.kt        DataStore + Tink AES-256-GCM, Keystore-wrapped
├── model/ClusterModels.kt   tolerant kotlinx.serialization models
├── ui/
│   ├── theme/               dark-only command-deck palette, state colours
│   ├── components/          StatusBadge, ConfirmActionDialog, DrainReasonDialog
│   └── screens/             Nodes, Jobs, Switch, Settings
└── viewmodel/               StateFlow UI state, polling, actions, messages
```

Tabs are named for the job rather than the plumbing: **Nodes**, **Queue**,
**Fabric**, **Link**.

## 3. Screens

**Nodes.** Head-node card for `mgmt01` — CPU, RAM, root disk as threshold-tinted
gauges (amber at 75%, red at 90%), 1-minute load, and a live LINK UP / LINK DOWN
badge carrying the last transport error. Then one card per node with a
colour-coded state pill, the Slurm `A/I/O/T` allocation and its bar, memory,
load, Netdata temperature and CPU, and the Slurm reason when non-empty. Nodes
flagged `*` get a NOT RESPONDING chip, `~` gets POWERED OFF.

Controls are state-aware: a drained or down node offers **Resume**, everything
else offers **Drain**; **Reboot** and **Wake** are always present. Drain opens a
reason field pre-filled from `R.string.drain_default_reason`; Resume, Reboot and
Wake each take a confirmation, with Reboot spelling out that running work is
lost. One action runs at a time, and each one refreshes the dashboard the moment
it returns.

**Queue.** `All / RUNNING / PENDING` chips over the squeue list — id, name, user,
partition, state, runtime and assigned nodes (pending jobs show the Slurm reason
in their place). Cancel is confirmed with the job's id, name and owner spelled
out. The tab icon carries a live badge of running + pending jobs.

**Queue → Submit job.** A form (name, partition, nodes, tasks, CPUs, time, memory,
work dir, commands) that builds an sbatch script, shows it, and submits it over SSH
as the Console's user with the phone key (`sbatch --parsable`, script on stdin).
Fields that go into `#SBATCH` lines are validated so they cannot add lines. It uses
mgmt01's host key pinned by the Console, so connect there once first.

**Queue → History.** A **Live | History** switch at the top of the Queue tab.
History lists finished jobs from Slurm accounting (`sacct`) for the last 24h, 7 or
30 days, filtered by outcome (failed, completed, cancelled, timeout, out of memory).
Tap a job for its record and steps (CPU time, memory peak, exit codes, work dir),
then **Output** or **Errors** for the end of its `.out`/`.err` file (64 KB, or the last
256 KB on request). History is loaded on demand, never polled.

**Console.** An interactive SSH terminal (ConnectBot's libvterm-based `termlib`)
with a Termux-style key row: `ESC / - HOME ↑ END PGUP` and `⇥ CTRL ALT ← ↓ → PGDN`.
CTRL/ALT apply to the next key on tap and lock on long-press.
- **mgmt01**: direct SSH over Tailscale to port 22. The phone signs in with an
  ECDSA P-256 key created in the Android Keystore (it never leaves the phone);
  copy its public key from the Console tab into `~/.ssh/authorized_keys` once.
- **Switch**: a second SSH connection tunnelled inside the mgmt01 one to
  `10.10.10.254:22` (the switch only accepts SSH from 10.10.10.1). SHA-1-era
  algorithms are enabled for that hop only; the switch password is asked each
  time and never stored.
- **Nodes**: pick any host (login01, node01, ...) to open a shell there, tunnelled
  through mgmt01 with the same user and phone key. If home directories are not
  shared, the key must also be in that node's `~/.ssh/authorized_keys`.
- **Copy / paste**: long-press or the Select button to select text, then the copy
  bubble; the Paste button types the clipboard into the shell.
- **Saved commands**: chips above the key row type a command + Enter (`sinfo`,
  `squeue`, `df -h`, ... and `show vlan` etc. on the switch). Long-press to edit,
  `+ add` for your own.
- Host keys are trusted on first use after showing their SHA-256 fingerprint,
  then pinned: a changed key is refused.

**Cluster status (bell).** The bell in the title bar shows how many critical and
warning alerts are active and opens **Alerts | Health | Audit**: active problems
(nodes down/drained, CPU temperature, switch links, Netdata alarms, failed jobs,
failing checks), mgmt01 health checks (services, chrony, NFS, disks, last backup),
and who drained/rebooted/woke/cancelled what. Tap an alert about a node to open it.

**Node detail.** Tap a node card for its CPU, memory, temperature, load and network
over 15 min to 24 h (from Netdata), its raised Netdata alarms, and disk SMART status.

**Background alerts and widget.** Every 15 minutes (Android's minimum), even with
the app closed, AEGIS asks the gateway for `/alerts` and posts a notification for
each new problem: critical (node/port down, critical Netdata alarms), warnings
(drained node, temperature, failing health checks) and failed jobs, each in its
own notification channel so they can be muted separately. Already-known problems
are not repeated; a problem that clears and comes back notifies again. The
**AEGIS status** home-screen widget shows the alert count, nodes up and running
jobs; tapping it opens the app (on the status screen when something is wrong).

**Fabric.** Mapped switch ports with an accent rail for health, link state,
negotiated speed, and an amber `↓10G` badge when a link is up but below its
`expected_mbps` — the 10G-at-1G case. `reachable: false` draws a warning banner
and leaves the last known port list readable underneath.

**Cluster users** (person icon in the top bar). Lists FreeIPA accounts with
status (active, disabled, failed logins), groups and password expiry, and can
create a user, disable/enable, reset the password and clear a login lockout. It
runs `ipa` on mgmt01 over the Console SSH login (phone key), so the gateway gets
no new powers. Each run uses a private Kerberos ticket cache: the admin password
goes in over the SSH channel's stdin (never on a command line), `kinit` reads it,
and the cache is destroyed when the command ends. The password stays in app
memory for 5 minutes and is never written to disk. New and reset passwords are
FreeIPA one-time passwords, shown once and not copied to the clipboard.

**Fingerprint unlock.** Reboot, drain, cancel job, submit job, opening a console
and every FreeIPA change ask for fingerprint, face or the screen lock first. A
phone with no screen lock set skips the prompt.

**Link.** Base URL, Bearer token (masked, with a reveal toggle), polling cadence
(2s / 3s / 5s / 10s / Paused), **Test connection** reporting the HTTP status or
network error verbatim with a node and job count, and Save. **Theme** switches
between Dark (default), Light and System; the terminal itself stays dark.

## 4. Polling and resilience

Polling is driven from `repeatOnLifecycle(Lifecycle.State.STARTED)`, so it stops
when the app backgrounds and fires an immediate poll on return. Changing the
interval or the connection restarts the loop through `collectLatest` without
leaking the old one; **Paused** polls once and then waits for the refresh button.

A failed poll never clears the screen: the last good snapshot stays, the badge
flips to LINK DOWN, and the error is shown in the head card. Timeouts, unknown
hosts, TLS failures and 401/403 are distinguished so the operator knows whether
to look at Tailscale or at the token. `hw.temp_c`, `hw.cpu_pct`, a missing `hw`
block and an unreachable switch are all valid partial states.

## 5. Security posture

`network_security_config.xml` denies cleartext everywhere, then re-permits it
only for `100.64.0.0/10` (enumerated as 64 prefix groups, since Android's matcher
has no CIDR support) and `*.ts.net`. A typo in the base URL cannot put a Bearer
token on the open internet. Running `tailscale cert` on `mgmt01` lets you delete
the cleartext block entirely.

The token is sealed with a Tink AES-256-GCM AEAD whose keyset is wrapped by an
Android Keystore master key, held in DataStore, written off the main thread, and
excluded from cloud backup and device transfer. If a future Tink release removes
`AndroidKeysetManager`, swap `TokenStore.aead()` for the replacement helper — it
is the only place that touches the keyset.

## 6. Milestones

| Milestone | Status | Where |
|---|---|---|
| **M1** Network & models | Done | `model/`, `data/`, `res/xml/network_security_config.xml` |
| **M2** Core UI & polling | Done | `MainActivity.kt`, `viewmodel/`, `ui/screens/` |
| **M3** Admin controls | Done | `ui/components/`, action paths in `ClusterRepository` |
| **M4** Release build | Rules in place, signing left to you | `proguard-rules.pro`, `app/build.gradle.kts` |
| **M5** Console & history | Done | `console/`, `ConsoleScreen.kt`, `HistoryScreen.kt` |
| **M6** Monitoring | Done | `StatusScreen.kt`, `NodeDetailScreen.kt`, `alerts/` (worker, notifications, widget) |
| **M7** SSH tools | Done | node shells, saved commands, `SubmitJobScreen.kt` |
| **M8** Users & unlock | Done | `IpaUsers.kt`, `UsersScreen.kt`, `security/Unlock.kt` |
| **M9** Theme | Done | `ui/theme/` |

The release build currently reuses the debug signing config so `assembleRelease`
works out of the box. Before shipping, create a keystore and replace it:

```kotlin
signingConfigs.create("release") {
    storeFile = file(providers.gradleProperty("aegisStoreFile").get())
    storePassword = providers.gradleProperty("aegisStorePassword").get()
    keyAlias = providers.gradleProperty("aegisKeyAlias").get()
    keyPassword = providers.gradleProperty("aegisKeyPassword").get()
}
```

Keep those four properties in `~/.gradle/gradle.properties`, never in the repo.

## 7. Acceptance checklist

- [ ] `GET /api/v1/dashboard` deserializes over Tailscale with Bearer auth (M1)
- [ ] 3s polling in the foreground; nothing on the wire while backgrounded (M2)
- [ ] Airplane mode shows LINK DOWN with a timeout message and keeps the last
      snapshot; recovery needs no restart (M2)
- [ ] Drain with a reason, then Resume, both reflected on the next poll (M3)
- [ ] Reboot and WoL each require confirmation before any request leaves (M3)
- [ ] Cancel removes the job from the queue and the tab badge drops (M3)
- [ ] A node with no Netdata chart shows `N/A`, not an error (M2)
- [ ] Switch marked unreachable shows the banner, ports still listed (M2)
- [ ] Console: mgmt01, a node and the switch each connect; a changed host key is refused
- [ ] Submit a job from the form; it appears in Live, then History with its output
- [ ] An alert raised on the cluster shows a notification within ~15 minutes
- [ ] Load users, reset a test user's password, log in with the one-time password
- [ ] Reboot, drain, cancel and console each ask for the fingerprint first
- [ ] Light and Dark both readable on every tab
- [ ] `assembleRelease` with R8: models still deserialize, no cleartext outside
      the tailnet, verified on a physical device (M4)

## 8. Known gaps

The plan's package was `com.cluster.father`; this uses `com.aegis.bastion` to
match the app name — a rename is a find-and-replace plus `applicationId` and
`namespace`. The JSON shape in `docs/API_CONTRACT.md` is what `aegis-gateway/` serves;
if a field is ever renamed there, change the `@SerialName` and nothing else moves. `./gradlew test` covers
state parsing, A/I/O/T handling, partial telemetry and the under-speed rule;
`ClusterRepository`'s error mapping is the next thing worth covering, and there
are no instrumentation tests yet.

The fingerprint prompt on Android 8.x (API 26-27) uses the library's own dialog,
which was not tried; Android 9 and later use the system prompt. Node shells need
the phone key in the node user's `authorized_keys` unless `/home` is shared.
FreeIPA management needs the `ipa` command on mgmt01. The R8 release build has
not been re-checked since the console libraries were added.
