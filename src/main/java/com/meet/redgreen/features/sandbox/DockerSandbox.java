package com.meet.redgreen.features.sandbox;

import com.meet.redgreen.error.AppException;
import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.*;

import static com.meet.redgreen.features.sandbox.DockerCli.failure;

@RequiredArgsConstructor
class DockerSandbox {
    private final DockerCli docker;

    private String diagnostics;

    String diagnostics() { return diagnostics; }

    int test(AgentConfig config, Path checkout, String selector) {
        try (var phase = new Phase(); var workspace = new WorkspaceCopy(checkout)) {
            workspace.prepare();
            makeReadable(workspace.directory);
            phase.start(config, workspace.directory);
            for (String step : List.of("setup", "build")) {
                var command = config.commands().get(step);
                if (command != null && phase.run(command) != 0) throw failure(step);
            }
            int exit = selector == null ? phase.run(config.commands().get("test"))
                    : phase.runSingle(config.commands().get("test_single"), selector);
            diagnostics = docker.output();
            if (exit >= 125) throw failure("test process");
            return exit;
        } catch (IOException e) {
            throw failure("workspace copy");
        }
    }

    private static void makeReadable(Path root) throws IOException {
        if (!Files.getFileStore(root).supportsFileAttributeView("posix")) return;
        try (var paths = Files.walk(root)) {
            for (Path path : paths.toList()) {
                var perms = Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS);
                perms.add(PosixFilePermission.GROUP_READ);
                perms.add(PosixFilePermission.OTHERS_READ);
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                        || perms.contains(PosixFilePermission.OWNER_EXECUTE)) {
                    perms.add(PosixFilePermission.GROUP_EXECUTE);
                    perms.add(PosixFilePermission.OTHERS_EXECUTE);
                }
                Files.setPosixFilePermissions(path, perms);
            }
        }
    }

    private final class Phase implements AutoCloseable {
        private final String network = "rg-" + UUID.randomUUID();
        private final String runtime = network + "-runner";
        private final Deque<List<String>> cleanup = new ArrayDeque<>();

        void start(AgentConfig config, Path directory) {
            cleanup.push(List.of("network", "rm", network));
            docker.require(List.of("network", "create", "--label=redgreen.sandbox=true", "--internal", "--opt",
                    "com.docker.network.bridge.gateway_mode_ipv4=isolated", network));
            for (var entry : config.services().entrySet()) {
                String alias = entry.getKey();
                var service = entry.getValue();
                var spec = SandboxCatalog.service(service.image());
                String name = network + "-svc-" + alias;
                var args = create(name, spec.memoryMb());
                args.addAll(List.of("--network-alias", alias, spec.image()));
                args.addAll(spec.command());
                docker.create(args, service.env());
                docker.require(List.of("start", name));
            }
            var args = create(runtime, 2048);
            args.addAll(List.of("--cap-drop=ALL", "--workdir=/work", "--entrypoint=/bin/sh",
                    config.runtimeImage(), "-c", "exec sleep infinity"));
            docker.create(args, config.env());
            docker.require(List.of("cp", directory.resolve(".").toString(), runtime + ":/work"));
            docker.require(List.of("start", runtime));
            long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
            config.services().forEach((alias, service) ->
                    await(alias, SandboxCatalog.service(service.image()), deadline));
        }

        private ArrayList<String> create(String name, int memory) {
            cleanup.push(List.of("rm", "-f", "-v", name));
            return new ArrayList<>(List.of("create", "--pull=never", "--name", name, "--network", network,
                    "--runtime=runsc", "--label=redgreen.sandbox=true",
                    "--log-driver=none", "--security-opt=no-new-privileges", "--cpus=2",
                    "--pids-limit=256", "--memory=" + memory + "m", "--memory-swap=" + memory + "m"));
        }

        private void await(String alias, SandboxCatalog spec, long deadline) {
            var probe = new ArrayList<>(List.of("exec", network + "-svc-" + alias));
            probe.addAll(spec.probe());
            var connect = List.of("exec", runtime, "bash", "-c", "exec 3<>/dev/tcp/" + alias + "/" + spec.port());
            while (System.nanoTime() < deadline) {
                if (docker.execute(Duration.ofSeconds(10), probe) == 0
                        && docker.execute(Duration.ofSeconds(10), connect) == 0) return;
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw failure("cancelled");
                }
            }
            throw failure("service readiness on port " + spec.port());
        }

        int run(List<String> command) {
            var args = new ArrayList<>(List.of("exec", runtime));
            args.addAll(command);
            return docker.execute(Duration.ofMinutes(10), args);
        }

        int runSingle(List<String> template, String selector) {
            return run(template.stream().map(arg -> arg.replace("{test}", selector)).toList());
        }

        @Override public void close() {
            boolean interrupted = Thread.interrupted();
            boolean failed = false;
            try {
                for (var action : cleanup) {
                    for (int attempt = 1; attempt <= 3; attempt++) {
                        try {
                            if (docker.execute(Duration.ofSeconds(15), action) == 0) break;
                        } catch (AppException.Internal e) {
                            interrupted |= Thread.interrupted();
                        }
                        if (attempt == 3) failed = true;
                    }
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
            if (failed) throw failure("cleanup");
        }
    }
}
