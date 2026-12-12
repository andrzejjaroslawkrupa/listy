#!/bin/bash
# Installs the Listy web page as a systemd service running as the user who calls sudo.
# Set the address first in ~/.config/listy/web.json (see listy-web.py), then: sudo ./install.sh
set -euo pipefail
[ "$(id -u)" = 0 ] || { echo "run with sudo"; exit 1; }
USER_NAME=${SUDO_USER:?run with sudo from your own account}
USER_HOME=$(getent passwd "$USER_NAME" | cut -d: -f6)
DIR=$(dirname "$(readlink -f "$0")")
CONFIG="$USER_HOME/.config/listy/web.json"
read -r HOST PORT < <(python3 -c 'import json,os,sys
p=sys.argv[1]; c=json.load(open(p)) if os.path.exists(p) else {}
print(c.get("host","127.0.0.1"), c.get("port",8770))' "$CONFIG")

# the service was called todo-web before the rename to Listy
if [ -f /etc/systemd/system/todo-web.service ]; then
  systemctl disable --now todo-web.service || true
  rm -f /etc/systemd/system/todo-web.service
fi

# older versions named each list in web.json: move those files into the one folder (links stay at the old places).
# The service is stopped meanwhile so nothing writes to the files.
systemctl stop listy-web.service 2>/dev/null || true
sudo -u "$USER_NAME" env HOME="$USER_HOME" LISTY_CONFIG="$CONFIG" python3 "$DIR/listy.py" migrate

sed -e "s|@USER@|$USER_NAME|g" -e "s|@DIR@|$DIR|g" -e "s|@HOME@|$USER_HOME|g" \
  "$DIR/listy-web.service" > /etc/systemd/system/listy-web.service
chmod 644 /etc/systemd/system/listy-web.service
systemctl daemon-reload
systemctl enable listy-web.service
systemctl restart listy-web.service
sleep 2
if curl -fsS -o /dev/null "http://$HOST:$PORT/api/lists"; then
  echo "OK: open http://$HOST:$PORT"
else
  echo "FAILED: see journalctl -u listy-web -n 30"; exit 1
fi
