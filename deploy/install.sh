#!/usr/bin/env bash
# Installs or updates AMCC as a service of the current user. Run: bash deploy/install.sh [your-email]
# Safe to run again: existing settings and data are kept.
set -euo pipefail

[[ $EUID -ne 0 ]] || { echo "Run this without sudo."; exit 1; }
SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CONF="$HOME/.config/amcc"
DATA="$HOME/.local/share/amcc"
[[ -f "$SRC/build/libs/amcc.jar" ]] || { echo "JAR missing. First run: ./gradlew bootJar"; exit 1; }
install -d -m 700 "$CONF" "$DATA"

if [[ ! -f "$CONF/amcc.env" ]]; then
  EMAIL="${1:-}"
  until [[ $EMAIL =~ ^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$ ]]; do
    read -rp "Your email (specialist account): " EMAIL
  done
  (umask 077; sed -e "s|^DB_FILE=.*|DB_FILE=$DATA/amcc.db|" -e "s|^APP_ADMIN_EMAIL=.*|APP_ADMIN_EMAIL=$EMAIL|" \
    "$SRC/deploy/amcc.env.example" > "$CONF/amcc.env")
fi

START="$(date '+%Y-%m-%d %H:%M:%S')"
systemctl --user stop amcc 2>/dev/null || true
install -m 600 "$SRC/build/libs/amcc.jar" "$DATA/amcc.jar"
install -D -m 644 "$SRC/deploy/amcc.service" "$HOME/.config/systemd/user/amcc.service"
systemctl --user daemon-reload
systemctl --user enable --now amcc
# Lets the service start at boot, before anyone logs in.
[[ "$(loginctl show-user "$USER" -p Linger --value)" == yes ]] || loginctl enable-linger "$USER" || echo "Note: AMCC will only start when you log in."

echo "Starting..."
for _ in $(seq 60); do
  if curl -fs -o /dev/null http://localhost:8090/api/auth/me; then
    sleep 2
    echo "AMCC is running: http://localhost:8090"
    LINK="$(journalctl --user -u amcc --since "$START" --no-pager -o cat | grep -o 'http[^ ]*mot-de-passe#[^ ]*' | tail -1 || true)"
    [[ -z $LINK ]] || printf 'Open this link to activate your account:\n%s\n' "$LINK"
    exit 0
  fi
  sleep 1
done
echo "AMCC did not start. Last log lines:"
journalctl --user -u amcc -n 30 --no-pager
exit 1
