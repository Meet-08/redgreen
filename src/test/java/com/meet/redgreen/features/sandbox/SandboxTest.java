package com.meet.redgreen.features.sandbox;

import com.meet.redgreen.error.AppException;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class SandboxTest {
    private static final UUID PROJECT = UUID.randomUUID();

    @TempDir Path authority;

    private RunApproval approve() throws Exception {
        UUID run = UUID.randomUUID();
        UUID incident = UUID.randomUUID();
        var approvals = Files.createDirectories(authority.resolve("approvals"));
        Files.writeString(approvals.resolve(run.toString()), run + "\n" + incident + "\n" + PROJECT + "\n"
                + Instant.now().getEpochSecond() + "\n");
        return new RunApproval(approvals, Files.createDirectories(authority.resolve("state")), run, incident);
    }

    private FixVerification approvedWorker(RecordingDocker docker) throws Exception {
        return new FixVerification(parser, new DockerSandbox(docker), approve());
    }

    @Test
    void rejectsOverlappingVerificationAndReleasesSlotAfterFailure(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("red-green.agent.yml"), YAML);
        var docker = new RecordingDocker();
        var worker = approvedWorker(docker);
        assertThrows(AppException.Conflict.class, () -> worker.verify(PROJECT, root, "Example", () -> {
            worker.verify(PROJECT, root, "Example", null);
            return root;
        }, () -> root));
        assertEquals(1, docker.removedNetworks.size());
        assertThrows(AppException.Forbidden.class, () -> worker.verify(UUID.randomUUID(), root, "Example", null));
    }

    @Test
    void standaloneWorkerVerifiesStagedSnapshots(@TempDir Path root) throws Exception {
        var grant = approve();
        Path policy = Files.createFile(authority.resolve("policy.properties"));
        root = Files.createDirectories(authority.resolve("jobs").resolve(grant.run().toString()));
        Files.writeString(root.resolve("incident-id"), grant.incident().toString());
        Files.writeString(root.resolve("project-id"), PROJECT.toString());
        Files.writeString(root.resolve("selector"), "Example.test");
        for (String phase : List.of("baseline", "red", "green")) {
            Files.writeString(Files.createDirectory(root.resolve(phase)).resolve("stage"), phase);
        }
        Files.writeString(root.resolve("baseline/red-green.agent.yml"), YAML);
        var stages = new ArrayList<String>();
        var docker = new RecordingDocker() {
            @Override void require(List<String> args) {
                if ("cp".equals(args.getFirst())) {
                    try {
                        stages.add(Files.readString(Path.of(args.get(1)).resolve("stage")));
                    } catch (java.io.IOException ex) {
                        fail(ex);
                    }
                }
                super.require(args);
            }
        };
        assertEquals(FixVerification.Outcome.PASSED, WorkerMain.execute(docker, policy, authority, grant.run()).outcome());
        assertEquals(List.of("baseline", "red", "green", "green"), stages);
    }

    @Test
    void requiresFreshMatchingOneUseApproval(@TempDir Path root) throws Exception {
        var docker = new RecordingDocker();
        var grant = approve();
        var worker = new FixVerification(parser, new DockerSandbox(docker), grant);
        var file = root.resolve("red-green.agent.yml");
        Files.writeString(file, YAML);
        assertThrows(AppException.Forbidden.class, () -> worker.verify(UUID.randomUUID(), root, "Example", null));
        var mismatch = new RunApproval(grant.directory(), grant.state(), grant.run(), UUID.randomUUID());
        assertThrows(AppException.Forbidden.class, () -> mismatch.claim(PROJECT));
        var receipt = grant.directory().resolve(grant.run().toString());
        var original = Files.readString(receipt);
        Files.delete(receipt);
        assertThrows(AppException.Forbidden.class, () -> worker.verify(PROJECT, root, "Example", null));
        Files.writeString(receipt, original.replaceFirst("[0-9]+\\n$", "1"));
        assertThrows(AppException.Forbidden.class, () -> worker.verify(PROJECT, root, "Example", null));
        assertTrue(docker.removedNetworks.isEmpty());
        Files.writeString(receipt, original);
        Files.writeString(file, YAML.replace("use tests", "new valid instructions"));
        worker.verify(PROJECT, root, "Example", () -> root, () -> root);
        assertThrows(AppException.Forbidden.class, () -> worker.verify(PROJECT, root, "Example", null));
        assertEquals(4, docker.removedNetworks.size());
    }

    private final AgentConfigParser parser = new AgentConfigParser(new RuntimeCatalog());
    private static final String YAML = """
            version: 1
            runtime: {image: 'java:25'}
            workspace: {source_root: src, test_root: test}
            generators:
              password: {type: random, length: 24}
              jwt: {type: base64, bytes: 64}
            services:
              db:
                image: postgres:16
                env:
                  POSTGRES_PASSWORD: ${{ generators.password }}
            env:
              PASSWORD: ${{ generators.password }}
              JWT: ${{ generators.jwt }}
            commands:
              setup: npm ci --offline
              build: npm run build
              test: ./gradlew test
              test_single: './gradlew test --tests "{test}"'
            permissions: {write: false}
            instructions: use tests
            """;

    @Test
    void selectsPinnedRuntimeAndPassesSelectorAsOneArgument(@TempDir Path root) throws Exception {
        String selector = "tests/test_order.py::TestOrder::test_total[big order $(echo example)]";
        String manifest = YAML.replace("java:25", "python:3.13").replace("./gradlew test --tests", "pytest").replace("./gradlew test", "pytest");
        Files.writeString(root.resolve("red-green.agent.yml"), manifest);
        var docker = new RecordingDocker() {
            @Override void create(List<String> args, Map<String, String> env) {
                super.create(args, env);
                if (args.contains("--workdir=/work")) assertTrue(args.contains(new RuntimeCatalog().resolve("python:3.13")));
            }

            @Override int execute(Duration timeout, List<String> args) {
                if (args.contains("pytest") && args.size() > 3) {
                    assertEquals(List.of("pytest", selector), args.subList(2, args.size()));
                }
                return super.execute(timeout, args);
            }
        };
        var result = approvedWorker(docker).verify(PROJECT, root, selector,
                new FixVerification.Changes() {
                    public void addRegressionTest() {}
                    public void applyPatch() {}
                });
        assertEquals(FixVerification.Outcome.PASSED, result.outcome());
        assertTrue(docker.commands.contains("pytest " + selector));
    }

    @Test
    void acceptsOnlyServerPinnedCustomToolchains() {
        var catalog = new RuntimeCatalog();
        String image = "registry.example.org/team/pytest@sha256:" + "a".repeat(64);
        assertThrows(AppException.BadRequest.class, () -> catalog.setRuntimes(Map.of("pytest", "python:latest")));
        catalog.setRuntimes(Map.of("pytest", image));
        var custom = new AgentConfigParser(catalog);
        assertEquals(image, custom.parse(YAML.replace("java:25", "pytest")).runtimeImage());
        assertThrows(AppException.BadRequest.class, () -> custom.parse(YAML.replace("java:25", image)));
    }

    @Test
    void resolvesOnceAndRedacts() {
        var config = parser.parse(YAML);
        var password = config.env().get("PASSWORD");
        assertEquals(24, password.length());
        assertEquals(password, config.services().get("db").env().get("POSTGRES_PASSWORD"));
        assertEquals(64, Base64.getDecoder().decode(config.env().get("JWT")).length);
        assertNotEquals(password, parser.parse(YAML).env().get("PASSWORD"));
        assertFalse(config.toString().contains(password));
        assertFalse(config.services().toString().contains(password));
    }

    @Test
    void rejectsInvalidOrUnsafeInput() {
        for (String invalid : List.of(YAML + "version: 1", YAML + "volumes: []",
                YAML.replace("src,", "../src,"), YAML.replace("postgres:16", "evil/image"),
                YAML.replace("POSTGRES_PASSWORD", "OTHER"), YAML.replace("length: 24", "length: -5"),
                YAML.replace("generators.jwt", "generators.missing"), YAML.replace("{test}", "all"),
                YAML.replace("java:25", "arbitrary:latest"), YAML.replace("npm ci --offline", "&s npm ci --offline"),
                YAML.replace("npm ci --offline", "sh evil.sh"), YAML.replace("npm run build", "npm run build && echo hello"),
                YAML.replace("write: false", "write: true"), YAML.replace("src,", ".github/workflows,"),
                YAML.replace("JWT:", "LD_PRELOAD:"), YAML.replace("JWT:", "NODE_OPTIONS:"),
                YAML.replace("POSTGRES_PASSWORD:", "PGDATA: tmp\n      POSTGRES_PASSWORD:"),
                YAML.replace("${{ generators.password }}", "hardcoded"), YAML.replace("test: ./gradlew test", "test: python -c evil"),
                YAML.replace("version: 1", "version: 2"), YAML + "---\nsecret")) {
            assertThrows(AppException.BadRequest.class, () -> parser.parse(invalid), invalid);
        }
    }

    @Test
    void verifiesWithFreshFixturesAndOnePassword(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("red-green.agent.yml"), YAML);
        var docker = new RecordingDocker();
        var verifier = approvedWorker(docker);
        var result = verifier.verify(PROJECT, root, "Example.test", new FixVerification.Changes() {
            public void addRegressionTest() { assertEquals(1, docker.removedNetworks.size()); }
            public void applyPatch() { assertEquals(2, docker.removedNetworks.size()); }
        });
        assertEquals(new FixVerification.Result(FixVerification.Outcome.PASSED, 1, 1, 0, 0), result);
        assertEquals(4, docker.removedNetworks.size());
        assertEquals(8, docker.removedContainers.size());
        assertEquals(1, docker.passwords.size());
        assertEquals(List.of("npm ci --offline", "npm run build", "./gradlew test",
                "npm ci --offline", "npm run build", "./gradlew test --tests Example.test",
                "npm ci --offline", "npm run build", "./gradlew test --tests Example.test",
                "npm ci --offline", "npm run build", "./gradlew test"), docker.commands);
    }

    @Test
    void startupFailureDiscardsPartialEnvironment(@TempDir Path root) {
        var docker = new RecordingDocker() {
            @Override int execute(Duration timeout, List<String> args) {
                if (args.getFirst().equals("start")) return 1;
                return super.execute(timeout, args);
            }
        };
        assertThrows(AppException.Internal.class, () -> new DockerSandbox(docker).test(parser.parse(YAML), root, null));
        assertEquals(1, docker.removedContainers.size());
        assertEquals(1, docker.removedNetworks.size());
        assertTrue(docker.commands.isEmpty());
    }

    @Test
    void passingRedStopsBeforePatch(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("red-green.agent.yml"), YAML);
        var docker = new RecordingDocker();
        docker.exits.clear();
        docker.exits.addAll(List.of(0, 0));
        var result = approvedWorker(docker).verify(PROJECT, root, "Example",
                new FixVerification.Changes() {
                    public void addRegressionTest() {}
                    public void applyPatch() { fail("Unexpected patch"); }
                });
        assertEquals(FixVerification.Outcome.NOT_REPRODUCED, result.outcome());
        assertEquals(2, docker.removedNetworks.size());
    }

    @Test
    void cleansUpOnCancellation(@TempDir Path root) {
        var docker = new RecordingDocker();
        docker.cancel = true;
        try {
            assertThrows(AppException.Internal.class, () -> new DockerSandbox(docker).test(parser.parse(YAML), root, null));
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(2, docker.removedContainers.size());
            assertEquals(1, docker.removedNetworks.size());
        } finally {
            Thread.interrupted();
        }
    }

    static class RecordingDocker extends DockerCli {
        final Set<String> removedNetworks = new HashSet<>();
        final Set<String> removedContainers = new HashSet<>();
        final Set<String> passwords = new HashSet<>();
        final List<String> commands = new ArrayList<>();
        final Deque<Integer> exits = new ArrayDeque<>(List.of(1, 1, 0, 0));
        boolean cancel;

        @Override void create(List<String> args, Map<String, String> env) {
            assertTrue(args.contains("--pull=never"));
            assertTrue(args.contains("--runtime=runsc"));
            assertTrue(args.contains("--label=redgreen.sandbox=true"));
            assertTrue(args.stream().anyMatch(a -> a.matches(".+@sha256:[a-f0-9]{64}")));
            passwords.add(env.getOrDefault("PASSWORD", env.get("POSTGRES_PASSWORD")));
        }

        @Override int execute(Duration timeout, List<String> args) {
            assertFalse(Thread.currentThread().isInterrupted());
            switch (args.getFirst()) {
                case "network" -> {
                    if (args.contains("rm")) removedNetworks.add(args.getLast());
                    else {
                        assertTrue(args.contains("--internal"));
                        assertTrue(args.contains("com.docker.network.bridge.gateway_mode_ipv4=isolated"));
                    }
                }
                case "rm" -> {
                    assertTrue(args.contains("-v"));
                    removedContainers.add(args.getLast());
                }
                case "exec" -> {
                    if (timeout.equals(Duration.ofMinutes(10))) {
                        commands.add(String.join(" ", args.subList(2, args.size())));
                        return commands.size() % 3 == 0 ? exits.remove() : 0;
                    }
                    if (cancel) {
                        Thread.currentThread().interrupt();
                        throw failure("cancelled");
                    }
                }
            }
            return 0;
        }

    }
}
