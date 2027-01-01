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
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD);
            var process = builder.start();
            try {
                if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) throw failure("timeout");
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
        return new AppException.Internal("Sandbox environment error during " + operation);
    }
}
