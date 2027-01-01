# Single EC2 worker

Keep Caddy, the backend and OpenObserve in production Compose. Configure the backend with the existing managed PostgreSQL endpoint. Only the backend needs those database credentials. The worker runs as a separate Linux account and takes no database connection, application configuration, AWS credentials or incoming network connections.

## Provision once

1. Build on the development or CI machine with `./gradlew workerDist`. Deploy `build/distributions/redgreen-worker.tar.gz` separately from the backend image. Extract the trusted release as root to an empty `/opt/redgreen-worker` with mode 0755. Keep the tree owned by root and readable by the worker. Stop active runs before upgrading.
2. Use a systemd Linux host with cgroup v2 and a dedicated, bounded filesystem mounted persistently at `/var/lib/redgreen-worker` (for example a separate 40 GiB encrypted EBS volume). Keep its root directory owned by root. The installer refuses to run on the root filesystem. Reserve enough space for pinned images and snapshots. Limit host journal growth separately.
3. Install Java 25, jq, util-linux, nftables, acl, uidmap, slirp4netns, dbus-user-session and [Docker Engine with rootless extras](https://docs.docker.com/engine/security/rootless/). Use a version supporting isolated gateway mode. Install the verified [gVisor release](https://gvisor.dev/docs/user_guide/install/) with runsc at `/usr/local/bin/runsc` and its matching sidecars. Rootless Docker creates the user namespace. Do not pass the standalone `runsc --rootless` flag. Check host AppArmor support for RootlessKit before proceeding.
4. Run `sudo bash /opt/redgreen-worker/install.sh`. This creates a dedicated unprivileged account, delegates the worker cgroup, enables the user daemon and installs the host firewall and systemd template. The existing system Docker daemon stays unchanged. The dedicated account must have at least 65536 non-overlapping subordinate UIDs and GIDs and no Docker group membership. The worker slice defaults to 7 GiB RAM, zero swap, two CPU equivalents and 3072 tasks. Adjust for the EC2 instance size. Do not flush the worker nftables table when updating host firewall rules.
5. Preload only reviewed digests from RuntimeCatalog and SandboxCatalog into the worker daemon. Provision offline archives from trusted build infrastructure that preserve the digest references. Verify each exact reference after import. Do not enable network pulls for the worker.

```bash
uid=$(id -u rgworker)
worker_docker() {
    sudo -u rgworker -H docker --host "unix:///run/user/$uid/docker.sock" "$@"
}
worker_docker load < reviewed-images.tar
worker_docker image inspect "$pinned_image" --format '{{json .RepoDigests}}'
sudo nft list table inet redgreen_worker
sudo systemctl show "user-$uid.slice" -p CPUQuotaPerSecUSec -p MemoryMax -p TasksMax
sudo systemctl start redgreen-worker@probe.service
sudo systemctl show redgreen-worker@probe.service -p ExecMainStatus -p ExecStopPost
```

Check for `ExecMainStatus=0` and a zero exit status in `ExecStopPost`. This exercises both the probe and cleanup under the same filesystem restrictions as a job. The unit exposes only the worker's rootless Docker socket under `/run/user`.

The probe needs the built-in Java 25 image. Verify the worker cannot reach the backend, instance metadata, external PostgreSQL or the internet before allowing real jobs. Never expose the daemon over TCP. Keep backend secrets and deployment files inaccessible to rgworker. The UID firewall applies to host sockets. Each phase also has its own internal bridge with no published ports. The shared host still has a common kernel and disk failure domain. Use a separate worker host for untrusted tenants.

## Enable automatic remediation on Ubuntu

1. Add `deploy/compose.worker.yml` after `deploy/compose.prod.yml` when starting Compose. Set `RG_PUBLISH_GID` to the numeric group ID printed by the installer. The backend writes grants and connects through a read-only mount of the IPC directory. Only the application socket is shared. Docker sockets stay private. The worker has read-only access to that directory. Keep the worker on a different UID from the backend. Verify ACLs after deployment and never mount this directory into a test container.
2. Remove any legacy `project.*` entries from `/etc/redgreen-worker/policy.properties` (0640 root:rgworker). An empty file uses the built-in image catalog. Optional reviewed image overrides use `runtime.alias=repository@sha256:<digest>`. Escape colons in aliases with a backslash. Manifest changes are validated automatically.
3. After a human confirms an approval, the backend publishes a grant within the next polling interval (30 seconds). Its filename is the approval row UUID used as the run ID. The four lines contain run ID, incident ID, project ID and approval time in epoch seconds. Grants expire one hour after approval. Never copy a grant into another job or generate one from client input.
4. Set GIT_COMMIT_EMAIL in the backend deployment environment to the public address for the Git commit author and committer. Use a GitHub-provided no-reply address belonging to the intended account if appropriate. GIT_COMMIT_NAME defaults to RedGreen. These map to app.github.commit-email and app.github.commit-name. The backend validates them when redgreen.worker.socket is configured. They are independent of the GitHub installation token and SMTP sender. No global Git configuration is changed.

5. After provisioning and probing, run the commands below. The service accepts one connection, holds the existing worker lock through the run, then restarts automatically. Stop it before using the probe or manual mode.

~~~bash
sudo systemctl enable --now redgreen-worker@serve.service
sudo systemctl status redgreen-worker@serve.service
sudo stat -c '%A %U %G' /var/lib/redgreen-worker/ipc/worker.sock
sudo journalctl -fu redgreen-worker@serve.service
~~~

Expect a socket owned by rgworker with group rgpublish and mode 0660. Deploy the matching backend image with Git installed, triage enabled, Azure and mail configured, and both Compose files. Only enable automatic remediation for repositories whose source may be processed by the configured model. The backend checks out repository contents in its temporary storage. Budget space for Git history and two working copies. Use a small test repository with a supported offline runner and a deterministic defect first.

Trigger a test incident with its commit SHA. Verify that no run starts before approval. Confirm the email action and inspect the run in PostgreSQL.

~~~sql
SELECT id, status, base_commit_sha, test_file_path, green_test_output, error_reason, pr_url,
       pr_email_attempts, pr_email_sent_at, pr_email_due_at
FROM fix_runs ORDER BY created_at DESC LIMIT 5;
~~~

Verify the PR contains only the new test and one production file, targets the default branch and remains unmerged. Repeat with a failing unrelated test and confirm no PR appears. The socket session has a two-hour limit. Interrupted active rows time out after three hours. Check GitHub before retrying any ambiguous publication failure. A remote branch or PR may exist if the backend stopped during publication. A new attempt requires fresh approval.

## Verify fix run emails

For a newly opened PR, check the project's alert inbox for a review request. It uses the approval SMTP settings. Set FRONTEND_URL to the public RedGreen address so the incident link opens correctly. Verify that the GitHub link opens the expected PR. Existing PRs are not backfilled.

A failed or timed-out run queues a separate outcome message for the project alert address. To test it, leave an unrelated suite failure in the test repository and confirm the final email names the failed step, gives the reason and links to the incident. An interrupted run that remains active for three hours is marked TIMED_OUT with its last recorded phase. No message is queued for an intermediate attempt. The V8 pr_email_* fields track delivery for all terminal outcomes.

The backend checks for queued mail every five seconds. Search its logs for the run ID and step=PR_EMAIL or step=FAILURE_EMAIL. A sent state means SMTP accepted the message. Delivery errors retry after one minute for up to five attempts without rerunning the fix. A crashed sender's lease expires after five minutes. If SMTP accepted mail before the backend recorded success, recovery can deliver a duplicate.

## Verify each step

Copy the run ID from the incident page. From the deployment directory, use your existing Compose project settings to filter both logs for that UUID.

~~~bash
run_id='replace-with-run-uuid'
docker compose -f compose.prod.yml -f compose.worker.yml logs --no-color backend | grep -F "run=$run_id "
sudo journalctl -u redgreen-worker@serve.service --no-pager | grep -F "run=$run_id "
~~~

The backend records human approval, grant publication, dispatch, checkout, sandbox readiness, baseline, Red generation, reproduction, test freeze, Green generation, regression verification, full suite, publication authorization, commit, push, PR number and cleanup. Look for step=REMEDIATION and the terminal state. A reproduced Red failure has exit=1. A successful regression and suite both have exit=0. Repeated attempts indicate a retry. If publication stops after a completed push, check GitHub before retrying.

The worker records manifest validation, grant consumption and each test invocation with its sequence, scope and exit code. Operational events omit raw test output, source, prompts and credentials. Keep both services at INFO level to see successful steps.

## Manual snapshot verification

For manual mode omit the socket property and IPC mount, retain the approval mount and stop the automatic service. Follow steps 1–3 above for the approval.

A trusted operator or dispatcher must verify the immutable commit and permitted changes, including protected paths. Stage a root-owned directory under `/var/lib/redgreen-worker/jobs/<run-uuid>/`. Provide plain UTF-8 files `project-id`, `incident-id` and `selector`, plus complete sanitized directories `baseline/` (approved checkout with red-green.agent.yml), `red/` (regression test added) and `green/` (test and patch). Use read-only access for rgworker, preserve executable bits and exclude credentials, symlinks and Git metadata. The validated baseline manifest drives all phases.

Publish the finished directory atomically. Use the lowercase canonical UUID from the approved run. Submit with the system manager as a trusted operator. Never grant the backend general systemd or Docker access.

```bash
sudo systemctl start "redgreen-worker@$run_id.service"
sudo journalctl -u "redgreen-worker@$run_id.service" --no-pager
sudo systemctl show "redgreen-worker@$run_id.service" -p ExecMainStatus
```

Exit 0 means a passing verification, 1 means verification failed, 2 means the worker aborted, and 75 means busy. A busy submission can be retried. The worker consumes a run ID once and retains its marker under state. The host file lock spans all phases and cleanup. The 90 minute systemd timeout bounds the run. Inspect service failures and remove staged inputs after processing. The next invocation also removes leftover labelled resources before starting. Monitor disk space and rotate retained job data. Keep spent markers for at least the full grant lifetime. Remove expired grants and markers through trusted host maintenance. The backend publishes approvals only. Snapshot preparation, service submission and requesting a fresh approval for retries remain separate operations.

To move the worker to a separate host later, install the same release there, transfer approved snapshots, backend grants, spent markers and policy through a trusted channel, and disable submissions on the old host. The concurrency limit is local to one worker host.
