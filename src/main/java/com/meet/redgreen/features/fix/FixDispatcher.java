package com.meet.redgreen.features.fix;

import com.meet.redgreen.features.sandbox.WorkerSession;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Semaphore;

@Component
@ConditionalOnProperty(name = "redgreen.worker.socket")
@Slf4j
public class FixDispatcher {
    private final Semaphore slot = new Semaphore(1);
    private final FixJobs jobs;
    private final FixGit git;
    private final FixLoop.Agents agents;
    private final Path socket;

    FixDispatcher(FixJobs jobs, FixGit git, ChatClient.Builder builder, @Value("${redgreen.worker.socket}") Path socket) {
        this.jobs = jobs;
        this.git = git;
        agents = new FixAgents(builder.build());
        this.socket = socket;
    }

    @Scheduled(fixedDelay = 60000)
    void expireInterruptedRuns() {
        jobs.expire();
    }

    public void submit(UUID run) {
        if (!slot.tryAcquire()) return;
        Thread.startVirtualThread(() -> {
            try (var worker = WorkerSession.connect(socket)) {
                jobs.claim(run).ifPresent(job -> execute(job, worker));
            } catch (Exception e) {
                log.warn("Dispatch unavailable for {} ({})", run, e.getClass().getSimpleName());
            } finally {
                slot.release();
            }
        });
    }

    void execute(FixJobs.Job job, WorkerSession worker) {
        Path repo = null;
        String stage = "checkout";
        FixGit.Pull pull = null;
        try {
            repo = Files.createTempDirectory("rg-checkout-");
            jobs.pin(job, git.checkout(job, repo));
            stage = "sandbox initialization";
            var roots = worker.start(job.run(), job.incident(), job.project(), repo);
            stage = "regression verification";
            var proof = FixLoop.run(repo, roots, job.context(), worker, agents, path -> jobs.freeze(job, path),
                    (phase, attempt, baseline) -> jobs.progress(job, phase, attempt, baseline));
            stage = "publication authorization";
            if (!jobs.verified(job, proof)) throw new IOException("Project unavailable");
            stage = "branch and PR publication";
            pull = git.publish(job, repo, proof);
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            log.warn("Run {} failed during {} ({})", job.run(), stage, e.getClass().getSimpleName());
        } finally {
            if (repo != null) {
                try (var files = Files.walk(repo)) {
                    for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
                } catch (IOException e) {
                    log.error("Checkout cleanup failed for {}", job.run());
                }
            }
            jobs.finish(job, pull, pull == null ? stage : null);
        }
    }
}
