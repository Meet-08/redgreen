#!/bin/bash
set -euo pipefail
umask 077
export PATH=/usr/local/bin:/usr/bin:/bin
unset DOCKER_CONTEXT DOCKER_TLS_VERIFY DOCKER_CERT_PATH
export DOCKER_HOST="unix:///run/user/$UID/docker.sock"
base=/var/lib/redgreen-worker
[[ $(id -un) == rgworker && $UID != 0 && -S /run/user/$UID/docker.sock ]]
mountpoint -q "$base"
exec 9>"$base/state/run.lock"
flock -n 9 || { echo 'Worker busy' >&2; exit 75; }

# Fail closed on a system daemon, missing resource controls or runtime substitution.
docker info --format '{{json .}}' | jq -e '
    (.SecurityOptions | index("name=rootless")) != null and
    .CgroupVersion == "2" and .CgroupDriver == "systemd" and
    .DefaultRuntime == "runsc" and .Runtimes.runsc.path == "/usr/local/bin/runsc"
' >/dev/null || {
    echo 'Expected rootless Docker with cgroup v2, systemd and runsc' >&2
    exit 2
}
for control in cpu memory pids; do
    grep -qw "$control" "/sys/fs/cgroup/user.slice/user-$UID.slice/user@$UID.service/cgroup.controllers"
done

cleanup() {
    local containers networks
    containers=$(docker ps -aq --filter label=redgreen.sandbox=true) || return 1
    if [[ -n $containers ]]; then
        docker rm -fv $containers >/dev/null || return 1
    fi
    networks=$(docker network ls -q --filter label=redgreen.sandbox=true) || return 1
    if [[ -n $networks ]]; then
        docker network rm $networks >/dev/null || return 1
    fi
}
cleanup
[[ $1 != cleanup ]] || exit 0
if [[ $1 == probe ]]; then
    docker run --rm --pull=never --runtime=runsc --network=none --cap-drop=ALL \
        --security-opt=no-new-privileges --memory=256m --cpus=1 --pids-limit=64 \
        --label=redgreen.sandbox=true --entrypoint=/bin/sh \
        eclipse-temurin@sha256:589ff4cc3f71aab462e7048a47a0d10edf57fbccde3fceea2281e610bf5880b4 \
        -ec 'dmesg | grep -i gvisor'
    exit 0
fi
[[ $1 == serve || $1 =~ ^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$ ]]
# The verifier claims the approval atomically after validating the staged manifest.
trap 'cleanup || exit 2' EXIT
java -Xmx384m -Djava.io.tmpdir="$base/tmp" -cp '/opt/redgreen-worker/lib/*' \
    com.meet.redgreen.features.sandbox.WorkerMain "$1"
