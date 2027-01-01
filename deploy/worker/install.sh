#!/bin/bash
# Run as root from the extracted, root-owned release on a systemd Linux host.
set -euo pipefail
[[ $EUID == 0 ]]
cd /opt/redgreen-worker
base=/var/lib/redgreen-worker
mountpoint -q "$base" || { echo "Mount a bounded, dedicated filesystem at $base first" >&2; exit 1; }
[[ -f /sys/fs/cgroup/cgroup.controllers && -x /usr/local/bin/runsc && -x /usr/bin/dockerd-rootless.sh ]]
for tool in docker java nft jq flock newuidmap newgidmap slirp4netns runuser setfacl; do
    command -v "$tool" >/dev/null
done
java -version 2>&1 | grep -q 'version "25[.]'
if ! id rgworker >/dev/null 2>&1; then
    useradd --user-group --create-home --home-dir "$base/home" --shell /usr/sbin/nologin rgworker
fi
uid=$(id -u rgworker)
[[ $uid -ge 1000 && $(id -Gn rgworker) == rgworker ]]
[[ $(getent passwd rgworker | cut -d: -f6) == "$base/home" ]]
for ranges in /etc/subuid /etc/subgid; do
    awk -F: '$1=="rgworker" && $3>=65536 {ok=1} END {exit !ok}' "$ranges"
done
install -d -o root -g rgworker -m 0750 "$base/jobs" /etc/redgreen-worker
# The backend gets the publish group. The worker can only read its grants.
getent group rgpublish >/dev/null || groupadd --system rgpublish
install -d -o rgworker -g rgpublish -m 2750 "$base/ipc"
install -d -o root -g rgpublish -m 2770 "$base/approvals"
setfacl -m u:rgworker:rx,d:u:rgworker:r--,d:o::--- "$base/approvals"
echo "RG_PUBLISH_GID=$(getent group rgpublish | cut -d: -f3)"
install -d -o rgworker -g rgworker -m 0700 "$base/state" "$base/tmp"
if [[ ! -e /etc/redgreen-worker/policy.properties ]]; then
    install -o root -g rgworker -m 0640 /dev/null /etc/redgreen-worker/policy.properties
fi
for unit in redgreen-worker-firewall.service redgreen-worker@.service; do
    sed "s/WORKER_UID/$uid/g" "$unit" > "/etc/systemd/system/$unit"
done
sed "s/WORKER_UID/$uid/g" worker.nft > /etc/redgreen-worker/worker.nft
install -d "/etc/systemd/system/user@$uid.service.d" "/etc/systemd/system/user-$uid.slice.d"
cat > "/etc/systemd/system/user@$uid.service.d/redgreen.conf" <<EOF
[Unit]
Requires=redgreen-worker-firewall.service
After=redgreen-worker-firewall.service
RequiresMountsFor=$base

[Service]
Delegate=cpu cpuset io memory pids
EOF
cat > "/etc/systemd/system/user-$uid.slice.d/redgreen.conf" <<EOF
[Slice]
MemoryMax=7G
MemorySwapMax=0
CPUQuota=200%
TasksMax=3072
EOF
install -d /etc/systemd/system/redgreen-worker@serve.service.d
cat > /etc/systemd/system/redgreen-worker@serve.service.d/session.conf <<EOF
[Service]
Type=simple
Restart=always
RestartSec=3
EOF
systemctl daemon-reload
systemctl enable --now redgreen-worker-firewall.service
loginctl enable-linger rgworker
systemctl start "user@$uid.service"
as_worker() {
    runuser -u rgworker -- env HOME="$base/home" XDG_RUNTIME_DIR="/run/user/$uid" "$@"
}
as_worker mkdir -p "$base/home/.config/systemd/user"
as_worker cp docker.service "$base/home/.config/systemd/user/docker.service"
as_worker systemctl --user daemon-reload
as_worker systemctl --user enable docker.service
as_worker systemctl --user restart docker.service
as_worker /bin/bash /opt/redgreen-worker/worker.sh cleanup
echo "Rootless worker ready for offline image provisioning and policy configuration."
