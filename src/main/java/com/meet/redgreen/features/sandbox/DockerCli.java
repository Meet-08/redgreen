package com.meet.redgreen.features.sandbox;

import com.meet.redgreen.error.AppException;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

@Slf4j
class DockerCli {
    private volatile String output = "";

    String output() { return output; }

    void create(List<String> args, Map<String, String> env) {
        if (env.isEmpty()) {
            require(args);
            return;
        }
        try {
            var file = Files.createTempFile("rg-", ".envlist");
            try {
                Files.write(file, env.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toList());
                var command = new ArrayList<>(args);
                command.addAll(1, List.of("--env-file", file.toString()));
                require(command);
            } finally {
                Files.deleteIfExists(file);
            }
        } catch (IOException e) {
            throw failure("environment file");
        }
    }

    void require(List<String> args) {
        if (execute(Duration.ofSeconds(60), args) != 0) throw failure(args.getFirst());
    }

    int execute(Duration timeout, List<String> args) {
        if (Thread.currentThread().isInterrupted()) throw failure("cancelled");
        var command = new ArrayList<>(List.of("docker"));
        command.addAll(args);
        try {
            var builder = new ProcessBuilder(command)
                    .redirectErrorStream(true);
            var process = builder.start();
            output = "";
            var reader = Thread.startVirtualThread(() -> {
                try (var stream = process.getInputStream()) {
                    byte[] head = stream.readNBytes(16384);
                    stream.transferTo(java.io.OutputStream.nullOutputStream());
                    output = new String(head, java.nio.charset.StandardCharsets.UTF_8);
                } catch (IOException ignored) {
                    // Missing diagnostics cannot establish reproduction.
                }
            });
            try {
                if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) throw failure("timeout");
                if (!reader.join(Duration.ofSeconds(5))) throw failure("output");
                return process.exitValue();
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw failure("cancelled");
        } catch (IOException e) {
            throw failure("Docker unavailable");
        }
    }

    static AppException.Internal failure(String operation) {
        log.error("Sandbox environment error during {}", operation);
        var error = new AppException.Internal("Sandbox environment error during " + operation);
        if ("timeout".equals(operation)) error.initCause(new java.util.concurrent.TimeoutException());
        return error;
    }
}
