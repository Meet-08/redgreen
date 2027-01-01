package com.meet.redgreen.features.sandbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkerSessionTest {
    @Test @Timeout(20) @ExtendWith(OutputCaptureExtension.class)
    void transfersApprovedBaselineAndIsolatesOverlays(@TempDir Path base, CapturedOutput output) throws Exception {
        UUID run = UUID.randomUUID(), incident = UUID.randomUUID(), project = UUID.randomUUID();
        var approvals = Files.createDirectory(base.resolve("approvals"));
        Files.createDirectory(base.resolve("state"));
        Files.writeString(approvals.resolve(run.toString()), run + "\n" + incident + "\n" + project + "\n"
                + Instant.now().getEpochSecond() + "\n");
        Path repo = Files.createDirectory(base.resolve("repo"));
        Files.writeString(repo.resolve("red-green.agent.yml"), """
                version: 1
                runtime: {image: 'java:25'}
                workspace: {source_root: src, test_root: tests}
                commands:
                  test: gradle test
                  test_single: 'gradle test --tests {test}'
                """);
        Files.createDirectory(repo.resolve(".git"));
        Files.writeString(repo.resolve(".git/config"), "excluded");
        Files.writeString(repo.resolve("original"), "baseline");
        DockerSandbox sandbox = mock(DockerSandbox.class);
        when(sandbox.test(any(), any(), any())).thenAnswer(call -> {
            if ("Timeout".equals(call.getArgument(2))) throw DockerCli.failure("timeout");
            Path work = call.getArgument(1);
            assertFalse(Files.exists(work.resolve(".git")));
            assertFalse(Files.exists(work.resolve("red-green.agent.yml")));
            assertEquals("baseline", Files.readString(work.resolve("original")));
            Files.writeString(work.resolve("original"), "mutated");
            if (call.getArgument(2) == null) {
                assertFalse(Files.exists(work.resolve("tests/New.java")));
                return 0;
            }
            assertEquals("new test", Files.readString(work.resolve("tests/New.java")));
            return 1;
        });
        when(sandbox.diagnostics()).thenReturn("diagnostic");
        try (var listener = ServerSocketChannel.open().bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
             var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var future = pool.submit(() -> {
                try (var server = new WorkerSession(listener.accept())) {
                    server.run(base, new RuntimeCatalog(), sandbox);
                }
                return true;
            });
            try (var client = new WorkerSession(SocketChannel.open(listener.getLocalAddress()))) {
                var roots = client.start(run, incident, project, repo);
                assertEquals("tests", roots.tests());
                assertEquals(0, client.test("", Map.of()).exit());
                Path overlay = Files.writeString(base.resolve("test"), "new test");
                assertEquals(new WorkerSession.Result(1, "diagnostic"),
                        client.test("New", Map.of("tests/New.java", overlay)));
                assertEquals(0, client.test("", Map.of()).exit());
                assertThrows(SocketTimeoutException.class, () -> client.test("Timeout", Map.of()));
            }
            var failure = assertThrows(ExecutionException.class, future::get);
            assertInstanceOf(TimeoutException.class, failure.getCause().getCause());
            String log = output.getAll();
            assertTrue(log.contains("run=" + run + " step=APPROVAL_GRANT state=consumed"));
            assertTrue(log.contains("run=" + run + " step=TEST sequence=2 scope=single state=completed exit=1"));
            assertTrue(log.contains("run=" + run + " step=WORKER state=closed"));
            assertFalse(log.contains("diagnostic"));
            assertTrue(Files.isDirectory(base.resolve("state").resolve(run.toString())));
        }
    }
}
