package com.meet.redgreen.features.sandbox;

import java.io.*;
import java.net.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;

// One connection per approval. A fresh worker process and host lock span the entire conversation.
@lombok.extern.slf4j.Slf4j
public final class WorkerSession implements AutoCloseable {
    private static final int TEST_TIMEOUT = -1;
    private static final java.time.Duration SESSION_LIMIT = java.time.Duration.ofHours(2);
    private final long connectedAt = System.nanoTime();

    public boolean deadlineReached() {
        return System.nanoTime() - connectedAt >= SESSION_LIMIT.toNanos();
    }

    private final SocketChannel socket;
    private final DataInputStream in;
    private final DataOutputStream out;

    public record Result(int exit, String output) {
        @Override public String toString() { return "Exit " + exit; }
    }

    public record Roots(String source, String tests, String command, String instructions) {}

    WorkerSession(SocketChannel socket) {
        this.socket = socket;
        in = new DataInputStream(new BufferedInputStream(Channels.newInputStream(socket)));
        out = new DataOutputStream(new BufferedOutputStream(Channels.newOutputStream(socket)));
    }

    public static WorkerSession connect(Path socket) throws IOException {
        return new WorkerSession(SocketChannel.open(UnixDomainSocketAddress.of(socket)));
    }

    public Roots start(UUID run, UUID incident, UUID project, Path checkout) throws IOException {
        for (UUID id : List.of(run, incident, project)) out.writeUTF(id.toString());
        Path manifest = checkout.resolve("red-green.agent.yml");
        if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)
                || Files.size(manifest) > AgentConfigParser.MAX_BYTES) throw new IOException("Invalid manifest");
        send(manifest, "red-green.agent.yml");
        try (var copy = new WorkspaceCopy(checkout)) {
            copy.prepare();
            try (var paths = Files.walk(copy.directory)) {
                for (Path file : paths.filter(Files::isRegularFile).toList()) {
                    send(file, copy.directory.relativize(file).toString().replace(File.separatorChar, '/'));
                }
            }
        }
        out.writeUTF("");
        out.flush();
        return new Roots(in.readUTF(), in.readUTF(), in.readUTF(), in.readUTF());
    }

    private void send(Path file, String path) throws IOException {
        out.writeUTF(path);
        out.writeBoolean(Files.isExecutable(file));
        out.writeLong(Files.size(file));
        Files.copy(file, out);
    }

    public Result test(String selector, Map<String, Path> changes) throws IOException {
        out.writeUTF(selector);
        for (var entry : changes.entrySet()) send(entry.getValue(), entry.getKey());
        out.writeUTF("");
        out.flush();
        var result = new Result(in.readInt(), in.readUTF());
        if (result.exit() == TEST_TIMEOUT) throw new java.net.SocketTimeoutException("Sandbox command timed out");
        return result;
    }

    static void serve(Path base, RuntimeCatalog catalog) throws IOException {
        Path path = base.resolve("ipc/worker.sock");
        Files.deleteIfExists(path);
        try (var listener = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            listener.bind(UnixDomainSocketAddress.of(path));
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-rw----"));
            try (var session = new WorkerSession(listener.accept())) {
                Thread deadline = Thread.startVirtualThread(() -> {
                    try {
                        Thread.sleep(SESSION_LIMIT);
                        session.close();
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    } catch (IOException ignored) {
                        // The connection is already closing.
                    }
                });
                try {
                    session.run(base, catalog, new DockerSandbox(new DockerCli()));
                } finally {
                    deadline.interrupt();
                }
            }
        }
    }

    void run(Path base, RuntimeCatalog catalog, DockerSandbox sandbox) throws IOException {
        UUID run = UUID.fromString(in.readUTF());
        UUID incident = UUID.fromString(in.readUTF());
        UUID project = UUID.fromString(in.readUTF());
        var grant = new RunApproval(base.resolve("approvals"), base.resolve("state"), run, incident);
        log.info("run={} step=SNAPSHOT state=receiving", run);
        try (var baseline = new WorkspaceCopy(base)) {
            receive(baseline.directory, 30000);
            Path manifest = baseline.directory.resolve("red-green.agent.yml");
            if (Files.size(manifest) > AgentConfigParser.MAX_BYTES) throw new IOException("Manifest too large");
            var config = new AgentConfigParser(catalog).parse(Files.readString(manifest));
            log.info("run={} step=MANIFEST state=validated", run);
            grant.claim(project);
            log.info("run={} step=APPROVAL_GRANT state=consumed", run);
            out.writeUTF(config.sourceRoot());
            out.writeUTF(config.testRoot());
            out.writeUTF(String.join(" ", config.commands().get("test_single")));
            out.writeUTF(config.instructions());
            out.flush();
            for (int phase = 0; phase < 10; phase++) {
                String selector;
                try { selector = in.readUTF(); } catch (EOFException done) { return; }
                if (!selector.isEmpty() && !validSelector(selector)) throw new IOException("Invalid selector");
                try (var copy = new WorkspaceCopy(baseline.directory)) {
                    copy.prepare();
                    receive(copy.directory, phase == 0 ? 0 : 2);
                    String scope = phase == 0 ? "baseline" : selector.isEmpty() ? "suite" : "single";
                    log.info("run={} step=TEST sequence={} scope={} state=started", run, phase + 1, scope);
                    int exit;
                    try {
                        exit = sandbox.test(config, copy.directory, selector.isEmpty() ? null : selector);
                    } catch (com.meet.redgreen.error.AppException.Internal e) {
                        if (e.getCause() instanceof java.util.concurrent.TimeoutException) {
                            out.writeInt(TEST_TIMEOUT);
                            out.writeUTF("");
                            out.flush();
                        }
                        throw e;
                    }
                    log.info("run={} step=TEST sequence={} scope={} state=completed exit={}", run, phase + 1, scope, exit);
                    out.writeInt(exit);
                    out.writeUTF(sandbox.diagnostics());
                    out.flush();
                }
            }
        } catch (IOException | RuntimeException ex) {
            log.warn("run={} step=WORKER state=failed error={}", run, ex.getClass().getSimpleName());
            throw ex;
        } finally {
            log.info("run={} step=WORKER state=closed", run);
        }
    }

    public static boolean validSelector(String value) {
        return value != null && value.matches("[a-zA-Z0-9_][a-zA-Z0-9_./:#$-]{0,511}") && !value.contains("..");
    }

    private void receive(Path root, int count) throws IOException {
        long remaining = 256L << 20;
        for (String name; !(name = in.readUTF()).isEmpty();) {
            boolean executable = in.readBoolean();
            long size = in.readLong();
            Path file = root.resolve(name).normalize();
            if (--count < 0 || size < 0 || (remaining -= size) < 0 || !file.startsWith(root)
                    || file.equals(root)) throw new IOException("Invalid snapshot");
            Files.createDirectories(file.getParent());
            try (var stream = Files.newOutputStream(file)) {
                while (size > 0) {
                    byte[] chunk = in.readNBytes((int) Math.min(size, 65536));
                    if (chunk.length == 0) throw new EOFException();
                    stream.write(chunk);
                    size -= chunk.length;
                }
            }
            if (executable && !Files.isExecutable(file) && !file.toFile().setExecutable(true, false)) throw new IOException("File mode");
        }
    }

    @Override public void close() throws IOException { socket.close(); }
}
