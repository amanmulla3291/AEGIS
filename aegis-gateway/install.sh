#!/bin/bash
# AEGIS gateway installer for mgmt01. Idempotent: re-run to upgrade the code;
# /etc/aegis/config.yaml, the token and action.conf are never overwritten.
#
#   sudo ./install.sh
set -euo pipefail

SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PREFIX=/opt/aegis-gateway
ETC=/etc/aegis
UNIT=/etc/systemd/system/aegis-gateway.service

say()  { printf '\033[1;36m==>\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m !\033[0m %s\n' "$*"; }
die()  { printf '\033[1;31m x\033[0m %s\n' "$*" >&2; exit 1; }

[[ $EUID -eq 0 ]] || die "run as root: sudo ./install.sh"
command -v systemctl >/dev/null || die "systemd is required"
command -v sudo >/dev/null || die "sudo is required (the gateway uses it for one wrapper command)"

say "Finding Python 3.9+"
PY=""
for cand in python3.13 python3.12 python3.11 python3.10 python3.9 python3; do
    if command -v "$cand" >/dev/null 2>&1 &&
       "$cand" -c 'import sys; sys.exit(0 if sys.version_info >= (3, 9) else 1)' 2>/dev/null; then
        PY="$(command -v "$cand")"; break
    fi
done
[[ -n "$PY" ]] || die "need Python >= 3.9:  RHEL/Rocky: dnf install python3.11   Ubuntu: apt install python3"
"$PY" -c 'import venv, ensurepip' 2>/dev/null ||
    die "$PY lacks venv:  Ubuntu/Debian: apt install python3-venv  (or python3.X-venv)"
say "Using $PY ($("$PY" -V 2>&1))"

say "Service user 'aegis'"
if ! id aegis >/dev/null 2>&1; then
    useradd --system --user-group --home-dir "$PREFIX" --no-create-home \
            --shell "$(command -v nologin || echo /sbin/nologin)" aegis
fi

say "Installing code to $PREFIX"
install -d -m 755 -o root -g root "$PREFIX"
rm -rf "$PREFIX/aegis_gateway"
cp -r "$SRC/aegis_gateway" "$PREFIX/"
find "$PREFIX/aegis_gateway" -name '__pycache__' -prune -exec rm -rf {} +
install -m 644 "$SRC/requirements.txt" "$SRC/README.md" "$SRC/config.example.yaml" "$PREFIX/"
install -m 755 "$SRC/aegisctl" "$PREFIX/aegisctl"
ln -sf "$PREFIX/aegisctl" /usr/local/sbin/aegisctl

if [[ ! -x "$PREFIX/venv/bin/python" ]]; then
    "$PY" -m venv "$PREFIX/venv"
fi
say "Installing Python dependencies (needs outbound HTTPS to PyPI)"
"$PREFIX/venv/bin/pip" install --quiet --disable-pip-version-check --upgrade pip
"$PREFIX/venv/bin/pip" install --quiet --disable-pip-version-check -r "$PREFIX/requirements.txt"
chown -R root:root "$PREFIX"

say "Config and token in $ETC"
install -d -m 750 -o root -g aegis "$ETC"
if [[ ! -f "$ETC/config.yaml" ]]; then
    install -m 640 -o root -g aegis "$SRC/config.example.yaml" "$ETC/config.yaml"
    FRESH_CONFIG=1
fi
if [[ ! -s "$ETC/token" ]]; then
    ( umask 027; "$PY" -c 'import secrets; print(secrets.token_hex(32))' > "$ETC/token" )
    chown root:aegis "$ETC/token"; chmod 640 "$ETC/token"
fi
[[ -f "$ETC/action.conf" ]] || install -m 644 -o root -g root "$SRC/system/action.conf" "$ETC/action.conf"

say "Privileged action wrapper + sudoers rule"
install -m 755 -o root -g root "$SRC/system/aegis-action" /usr/local/sbin/aegis-action
tmp="$(mktemp)"; cp "$SRC/system/aegis-sudoers" "$tmp"
visudo -cf "$tmp" >/dev/null || { rm -f "$tmp"; die "sudoers rule failed validation"; }
install -m 440 -o root -g root "$tmp" /etc/sudoers.d/aegis; rm -f "$tmp"

say "Node allowlist for actions"
"$PREFIX/aegisctl" allowlist

say "Validating config"
( cd "$PREFIX" && sudo -u aegis "$PREFIX/venv/bin/python" -c \
    'from aegis_gateway.config import load_config; load_config("/etc/aegis/config.yaml")' ) ||
    die "config.yaml is invalid - fix it and re-run"

say "systemd unit"
install -m 644 "$SRC/system/aegis-gateway.service" "$UNIT"
systemctl daemon-reload
systemctl enable --quiet aegis-gateway
systemctl restart aegis-gateway
sleep 2
if systemctl is-active --quiet aegis-gateway; then
    say "aegis-gateway is running"
else
    warn "aegis-gateway did not start:  journalctl -u aegis-gateway -n 50"
fi

cat <<EOM

  Bearer token (paste into the app's Link tab):
      $(cat "$ETC/token")

  Next:
    1. sudo nano $ETC/config.yaml       node MACs, switch IP/community/ports
    2. sudo aegisctl apply              refresh allowlist, restart, run a check
    3. sudo tailscale serve --bg 8000   HTTPS on your tailnet (see README)
    4. aegisctl url                     the base URL for the app
EOM
[[ -n "${FRESH_CONFIG:-}" ]] && warn "config.yaml was created from the example - edit it before step 2"
exit 0
