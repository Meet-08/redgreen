package com.meet.redgreen.features.sandbox;

import com.meet.redgreen.error.AppException;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

public final class WorkerMain {
    private WorkerMain() {}

    public static void main(String[] args) {
        try {
            if (args.length != 1) throw new AppException.BadRequest("Expected run ID");
            if ("serve".equals(args[0])) {
                WorkerSession.serve(Path.of("/var/lib/redgreen-worker"), catalog(Path.of("/etc/redgreen-worker/policy.properties")));
                return;
            }
            UUID id = UUID.fromString(args[0]);
            var result = execute(new DockerCli(), Path.of("/etc/redgreen-worker/policy.properties"),
                    Path.of("/var/lib/redgreen-worker"), id);
            System.out.println(result);
            if (result.outcome() != FixVerification.Outcome.PASSED) System.exit(1);
        } catch (IOException | RuntimeException ex) {
            // Never log arbitrary repository text, paths, configuration or exception traces.
            System.err.println("Verification aborted (" + ex.getClass().getSimpleName() + ")");
            System.exit(2);
        }
    }

    static FixVerification.Result execute(DockerCli docker, Path policy, Path base, UUID run) throws IOException {
        Path job = base.resolve("jobs").resolve(run.toString());
        var catalog = catalog(policy);
        for (Path dir : List.of(job, job.resolve("baseline"), job.resolve("red"), job.resolve("green"))) {
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) throw new AppException.BadRequest("Missing snapshot");
        }
        return staged(docker, base, run, job, catalog);
    }

    private static RuntimeCatalog catalog(Path policy) throws IOException {
        var images = new HashMap<String, String>();
        var settings = new Properties();
        try (var stream = Files.newBufferedReader(policy)) {
            settings.load(stream);
        }
        for (String key : settings.stringPropertyNames()) {
            String value = settings.getProperty(key);
            if (key.startsWith("runtime.")) {
                images.put(key.substring("runtime.".length()), value);
            } else {
                throw new AppException.BadRequest("Invalid worker policy");
            }
        }
        var catalog = new RuntimeCatalog();
        catalog.setRuntimes(images);
        return catalog;
    }

    private static FixVerification.Result staged(DockerCli docker, Path base, UUID run, Path job,
                                                  RuntimeCatalog catalog) throws IOException {
        var incident = UUID.fromString(Files.readString(job.resolve("incident-id")).strip());
        var approval = new RunApproval(base.resolve("approvals"), base.resolve("state"), run, incident);
        var verifier = new FixVerification(new AgentConfigParser(catalog), new DockerSandbox(docker), approval);
        var project = UUID.fromString(Files.readString(job.resolve("project-id")).strip());
        String selector = Files.readString(job.resolve("selector")).strip();
        return verifier.verify(project, job.resolve("baseline"), selector, () -> job.resolve("red"),
                () -> job.resolve("green"));
    }
}
