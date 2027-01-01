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
        jobs.expireWaiting().forEach(run -> log.warn("run={} step=DISPATCH state=timed_out", run));
        jobs.expire().forEach(run -> log.warn("run={} step=REMEDIATION state=timed_out", run));
    }

    public void submit(UUID run) {
        if (!slot.tryAcquire()) {
            log.debug("run={} step=DISPATCH state=busy", run);
            return;
        }
        Thread.startVirtualThread(() -> {
            try (var worker = WorkerSession.connect(socket)) {
                log.info("run={} step=DISPATCH state=connected", run);
                jobs.claim(run).ifPresentOrElse(job -> execute(job, worker),
                        () -> log.warn("run={} step=CLAIM state=skipped", run));
            } catch (Exception e) {
                log.warn("run={} step=DISPATCH state=failed error={}", run, e.getClass().getSimpleName());
            } finally {
                slot.release();
            }
        });
    }

    private static boolean timedOut(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.util.concurrent.TimeoutException || cause instanceof java.net.SocketTimeoutException
                    || cause instanceof java.net.http.HttpTimeoutException) return true;
        }
        return false;
    }

    void execute(FixJobs.Job job, WorkerSession worker) {
        Path repo = null;
        FixFailure failure = FixFailure.CHECKOUT;
        FixGit.Pull pull = null;
        var trace = new FixPhase.Trace(job.run(), (phase, attempt, baseline) -> jobs.progress(job, phase, attempt, baseline));
        try {
            log.info("run={} incident={} step=CLAIM state=completed", job.run(), job.incident());
            log.info("run={} step=CHECKOUT state=started", job.run());
            repo = Files.createTempDirectory("rg-checkout-");
            String sha = git.checkout(job, repo);
            jobs.pin(job, sha);
            log.info("run={} step=CHECKOUT state=completed sha={}", job.run(), sha);
            failure = FixFailure.SANDBOX;
            log.info("run={} step=SANDBOX state=started", job.run());
            var roots = worker.start(job.run(), job.incident(), job.project(), repo);
            log.info("run={} step=SANDBOX state=ready", job.run());
            failure = null;
            var proof = FixLoop.run(repo, roots, job.context(), worker, agents, path -> jobs.freeze(job, path), trace);
            failure = FixFailure.AUTHORIZATION;
            log.info("run={} step=AUTHORIZE_PUBLICATION state=started", job.run());
            if (!jobs.verified(job, proof)) throw new IOException("Project unavailable");
            log.info("run={} step=AUTHORIZE_PUBLICATION state=approved", job.run());
            failure = FixFailure.PUBLISH;
            pull = git.publish(job, repo, proof);
        } catch (Exception e) {
            if (failure == null) {
                trace.outcome("aborted");
                failure = trace.failure();
            }
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                failure = FixFailure.INTERRUPTED;
            } else if (timedOut(e) || (e instanceof IOException && worker.deadlineReached() && failure != FixFailure.PUBLISH)) {
                failure = FixFailure.TIMEOUT;
            } else if (e instanceof java.io.EOFException || e instanceof java.nio.channels.ClosedChannelException) {
                failure = FixFailure.WORKER;
            }
            log.warn("run={} step=REMEDIATION state=aborted reason={} error={}", job.run(), failure, e.getClass().getSimpleName());
        } finally {
            if (repo != null) {
                try (var files = Files.walk(repo)) {
                    for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
                    log.info("run={} step=CLEANUP state=completed", job.run());
                } catch (IOException e) {
                    log.error("run={} step=CLEANUP state=failed", job.run());
                }
            }
            jobs.finish(job, pull, pull == null ? failure : null);
            String state = pull != null ? "pr_opened" : failure == FixFailure.TIMEOUT ? "timed_out" : "failed";
            log.info("run={} step=REMEDIATION state={}", job.run(), state);
        }
    }
}
