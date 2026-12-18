#!/bin/bash
# AEGIS preflight for mgmt01 - read-only. Reports what the gateway needs, what is
# already in place, and prints a starter `nodes:` block with MACs it can see.
#
#   sudo ./preflight.sh                       # everything except the switch
#   sudo ./preflight.sh 10.10.0.2 public      # also test SNMP on the DGS-1250-52X
set -uo pipefail

SWITCH="${1:-}"
COMMUNITY="${2:-public}"
NETDATA="${NETDATA_URL:-http://127.0.0.1:19999}"

ok()   { printf '  \033[32m✓\033[0m %s\n' "$*"; }
bad()  { printf '  \033[31m✗\033[0m %s\n' "$*"; FAILS=$((FAILS+1)); }
note() { printf '  \033[33m!\033[0m %s\n' "$*"; WARNS=$((WARNS+1)); }
hdr()  { printf '\n\033[1m%s\033[0m\n' "$*"; }
FAILS=0; WARNS=0

[[ $EUID -eq 0 ]] || echo "(not root: SSH-to-node and some checks will be skipped - use sudo)"
SYSPY="$(command -v python3 || true)"
json() { [[ -n "$SYSPY" ]] && "$SYSPY" -c "$1" 2>/dev/null; }

hdr "1. Host"
. /etc/os-release 2>/dev/null && ok "$PRETTY_NAME, $(hostname -s)"
PYOK=""
for c in python3.13 python3.12 python3.11 python3.10 python3.9 python3; do
    if command -v "$c" >/dev/null && "$c" -c 'import sys; sys.exit(0 if sys.version_info>=(3,9) else 1)' 2>/dev/null; then
        PYOK="$c"; break
    fi
done
if [[ -n "$PYOK" ]]; then
    ok "Python 3.9+: $($PYOK -V 2>&1) ($PYOK)"
    "$PYOK" -c 'import venv, ensurepip' 2>/dev/null || bad "python venv missing  -> apt install python3-venv"
else
    bad "no Python >= 3.9  -> dnf install python3.11  |  apt install python3 python3-venv"
fi
command -v curl >/dev/null && ok "curl present" || bad "curl missing"
if curl -s -o /dev/null --max-time 5 https://pypi.org/simple/fastapi/; then
    ok "PyPI reachable (install.sh can fetch dependencies)"
else
    note "PyPI not reachable - install.sh needs outbound HTTPS or a local wheel mirror"
fi
if ss -ltn 2>/dev/null | grep -qE '[:.]8000\s'; then
    note "port 8000 already in use - change listen.port in config.yaml"
else
    ok "port 8000 free"
fi

hdr "2. Slurm"
SLURM_NODES=""
for t in sinfo squeue scontrol scancel; do
    command -v "$t" >/dev/null && ok "$t: $(command -v $t)" || bad "$t not on PATH (set slurm.bin_dir and SLURM_BIN in action.conf)"
done
if command -v scontrol >/dev/null; then
    scontrol ping 2>/dev/null | grep -q "UP" && ok "slurmctld answers: $(scontrol ping 2>/dev/null | head -1 | xargs)" \
        || bad "scontrol ping does not report UP"
fi
if command -v sinfo >/dev/null; then
    out="$(sinfo -N -h -o '%N|%T|%C' 2>&1)"
    if [[ $? -eq 0 && -n "$out" ]]; then
        SLURM_NODES="$(cut -d'|' -f1 <<<"$out" | sort -u | tr '\n' ' ')"
        ok "sinfo sees: $SLURM_NODES"
        while IFS='|' read -r n s c; do printf '      %-10s %-12s %s\n' "$n" "$s" "$c"; done <<<"$(sort -u <<<"$out")"
    else
        bad "sinfo failed: $out"
    fi
fi
systemctl is-active --quiet munge 2>/dev/null && ok "munge running" || note "munge not active on this host"
if command -v sacct >/dev/null; then
    out="$(sacct --noheader --parsable2 --allusers --allocations --starttime now-7days \
           --format=JobID,StdOut 2>&1)"
    if [[ $? -eq 0 ]]; then
        ok "sacct (job history): $(grep -c . <<<"$out") job(s) in the last 7 days"
    elif grep -q 'StdOut' <<<"$out"; then
        note "sacct works but has no StdOut field (Slurm too old) - History works, Output does not"
    else
        note "sacct failed - History tab will be empty: ${out:0:120}"
    fi
else
    note "sacct not on PATH - History tab needs Slurm accounting (slurmdbd)"
fi
grep -qiE '^\s*PrivateData=.*jobs' /etc/slurm/slurm.conf 2>/dev/null &&
    note "PrivateData=jobs set - the aegis user will only see its own jobs in squeue"

hdr "3. Netdata (telemetry for node temp / CPU)"
INFO="$(curl -s --max-time 3 "$NETDATA/api/v1/info")"
CHILDREN=""
if [[ -n "$INFO" ]]; then
    ver="$(echo "$INFO" | json 'import json,sys; print(json.load(sys.stdin).get("version","?"))')"
    ok "Netdata on mgmt01 answers ($ver)"
    CHILDREN="$(echo "$INFO" | json 'import json,sys,socket
me = socket.gethostname().split(".")[0]
hosts = json.load(sys.stdin).get("mirrored_hosts") or []
print(" ".join(h for h in hosts if h.split(".")[0] != me))')"
    [[ -n "$CHILDREN" ]] && ok "children streaming to it: $CHILDREN" \
        || note "no children stream to mgmt01 - nodes need their own Netdata, or stream here (README §Netdata)"
else
    bad "no Netdata at $NETDATA"
fi
for n in $SLURM_NODES; do
    short="${n%%.*}"
    if [[ " $CHILDREN " == *" $short"* || " $CHILDREN " == *" $n "* ]]; then
        ok "$n: telemetry via mgmt01 parent"
    elif curl -s -o /dev/null --max-time 2 "http://$n:19999/api/v1/info"; then
        ok "$n: telemetry via its own Netdata on :19999"
    else
        note "$n: no Netdata reachable - temp/CPU will show N/A in the app"
    fi
done

hdr "4. Tailscale"
if command -v tailscale >/dev/null; then
    TS="$(tailscale status --json 2>/dev/null)"
    state="$(echo "$TS" | json 'import json,sys; print(json.load(sys.stdin).get("BackendState",""))')"
    [[ "$state" == "Running" ]] && ok "tailscaled Running" || bad "tailscale not up (state: ${state:-unknown})  -> sudo tailscale up"
    dns="$(echo "$TS" | json 'import json,sys; print(json.load(sys.stdin).get("Self",{}).get("DNSName","").rstrip("."))')"
    ip4="$(tailscale ip -4 2>/dev/null | head -1)"
    [[ -n "$ip4" ]] && ok "tailnet IP $ip4  MagicDNS ${dns:-<off>}"
    certs="$(echo "$TS" | json 'import json,sys; print(" ".join(json.load(sys.stdin).get("CertDomains") or []))')"
    if [[ -n "$certs" ]]; then
        ok "HTTPS certificates enabled ($certs) - use: tailscale serve --bg 8000"
    else
        note "HTTPS certs not confirmed - enable MagicDNS + HTTPS in the admin console DNS page, or use http://$ip4:8000/"
    fi
    tailscale serve status 2>/dev/null | grep -q 8000 && ok "tailscale serve already proxies :8000"
else
    bad "tailscale not installed  -> curl -fsSL https://tailscale.com/install.sh | sh && sudo tailscale up"
fi

hdr "5. Reboot path (root SSH from mgmt01 to nodes)"
if [[ $EUID -eq 0 ]]; then
    for n in $SLURM_NODES; do
        if ssh -o BatchMode=yes -o ConnectTimeout=3 -o StrictHostKeyChecking=yes "root@$n" true 2>/dev/null; then
            ok "$n: root SSH works"
        else
            note "$n: root SSH failed - Reboot will fail (or set REBOOT_METHOD=scontrol)"
        fi
    done
    grep -qiE '^\s*RebootProgram=' /etc/slurm/slurm.conf 2>/dev/null &&
        ok "RebootProgram set in slurm.conf (REBOOT_METHOD=scontrol possible)"
else
    note "skipped (needs sudo)"
fi

hdr "6. Wake-on-LAN (MACs as seen from mgmt01)"
declare -A MACS
for n in $SLURM_NODES; do
    ip="$(getent ahostsv4 "$n" 2>/dev/null | awk 'NR==1{print $1}')"
    [[ -z "$ip" ]] && { note "$n: does not resolve"; continue; }
    ping -c1 -W1 "$ip" >/dev/null 2>&1
    mac="$(ip neigh show "$ip" 2>/dev/null | awk '/lladdr/{print $5; exit}')"
    if [[ -n "$mac" ]]; then MACS[$n]="$mac"; ok "$n $ip $mac"
    else note "$n $ip: MAC unknown (node off?) - read it with: ssh $n ip link"; fi
done
bcast="$(ip -o -4 addr show scope global 2>/dev/null | awk '$0 !~ /tailscale/ && /brd/{for(i=1;i<=NF;i++) if($i=="brd") print $4" "$(i+1)}' | head -3)"
[[ -n "$bcast" ]] && ok "LAN broadcast candidates (iface/cidr brd):" && echo "$bcast" | sed 's/^/      /'
note "WoL also needs it enabled in each node's BIOS and: ethtool -s <nic> wol g"

hdr "7. Switch SNMP"
if ! command -v snmpget >/dev/null; then
    bad "snmpget missing  -> dnf install net-snmp-utils  |  apt install snmp"
fi
if [[ -n "$SWITCH" ]] && command -v snmpget >/dev/null; then
    descr="$(snmpget -v2c -c "$COMMUNITY" -t1 -r1 -Oqv -m '' "$SWITCH" 1.3.6.1.2.1.1.1.0 2>&1)"
    if [[ $? -eq 0 ]]; then
        ok "$SWITCH answers: $descr"
        echo "      ifIndex -> ifName (map these into switch.ports):"
        snmpwalk -v2c -c "$COMMUNITY" -t1 -r1 -Oqn -m '' "$SWITCH" 1.3.6.1.2.1.31.1.1.1.1 2>/dev/null \
            | tr -d '"' | sed -E 's/^[^ ]*\.([0-9]+) /\1 /' | head -60 \
            | awk '{printf "      %4s=%-12s", $1, $2; if (NR % 4 == 0) print ""} END {print ""}'
    else
        bad "no SNMP answer from $SWITCH ($descr) - enable SNMP + a read-only community on the switch"
    fi
elif [[ -z "$SWITCH" ]]; then
    note "pass the switch IP to test it:  sudo ./preflight.sh <switch-ip> <community>"
fi

hdr "Starter nodes: block for /etc/aegis/config.yaml"
echo "nodes:"
for n in $SLURM_NODES; do printf '  %-8s {mac: "%s"}\n' "$n:" "${MACS[$n]:-}"; done

printf '\n%d problem(s), %d note(s).\n' "$FAILS" "$WARNS"
[[ $FAILS -eq 0 ]] && echo "Ready for: sudo ./install.sh"
exit 0
