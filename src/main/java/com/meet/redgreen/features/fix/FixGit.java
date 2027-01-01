package com.meet.redgreen.features.fix;

import com.meet.redgreen.features.github.GitHubAppService;
import com.meet.redgreen.error.AppException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Component
@ConditionalOnProperty(name = "redgreen.worker.socket")
@Slf4j
final class FixGit {
    private final GitHubAppService app;
    private final RestClient api;

    private final String commitName;
    private final String commitEmail;

    FixGit(GitHubAppService app, @Qualifier("githubApiRestClient") RestClient api,
           @Value("${app.github.commit-name}") String commitName,
           @Value("${app.github.commit-email}") String commitEmail) {
        AppException.require(commitName, "app.github.commit-name");
        AppException.require(commitEmail, "app.github.commit-email (GIT_COMMIT_EMAIL)");
        if (commitName.matches("(?s).*[<>\\p{Cntrl}].*") || !commitEmail.matches("[^@<>\\s\\p{Cntrl}]+@[^@<>\\s\\p{Cntrl}]+")) {
            throw new AppException.BadRequest("Invalid Git commit identity");
        }
        this.commitName = commitName.strip();
        this.commitEmail = commitEmail;
        this.app = app;
        this.api = api;
    }

    record Pull(int number) {}

    private String token(FixJobs.Job job, boolean publish) {
        var permissions = publish ? Map.of("contents", "write", "pull_requests", "write") : Map.of("contents", "read");
        return app.mintInstallationToken(job.installation(), job.repoId(), permissions).token();
    }

    String checkout(FixJobs.Job job, Path repo) throws IOException, InterruptedException, TimeoutException {
        if (!job.repo().matches("[\\w-]+/[\\w.-]+") || job.repo().contains("..")
                || !job.base().matches("[\\w][\\w./-]*") || job.base().contains("..")
                || !job.sha().matches("HEAD|[a-fA-F0-9]{7,40}")) throw new IOException("Invalid target");
        git(repo, null, "init", "-q");
        git(repo, null, "remote", "add", "origin", "https://github.com/" + job.repo() + ".git");
        git(repo, token(job, false), "fetch", "--no-tags", "origin", "refs/heads/" + job.base());
        String ref = job.sha().equals("HEAD") ? "FETCH_HEAD" : job.sha();
        String sha = git(repo, null, "rev-parse", "--verify", ref + "^{commit}");
        if (!sha.matches("[a-f0-9]{40}") || (!ref.equals("FETCH_HEAD") && !sha.startsWith(ref.toLowerCase(Locale.ROOT))))
            throw new IOException("Unexpected commit");
        git(repo, null, "merge-base", "--is-ancestor", sha, "FETCH_HEAD");
        git(repo, null, "checkout", "-q", "--detach", sha);
        return sha;
    }

    Pull publish(FixJobs.Job job, Path repo, FixLoop.Verified proof) throws IOException, InterruptedException, TimeoutException {
        git(repo, null, "add", "--", proof.test(), proof.source());
        var staged = git(repo, null, "diff", "--cached", "--name-only").lines().toList();
        if (staged.size() != 2 || !staged.containsAll(List.of(proof.test(), proof.source())))
            throw new IOException("Unexpected staged paths");
        for (String path : staged) {
            if (!git(repo, null, "hash-object", "--no-filters", "--", path)
                    .equals(git(repo, null, "rev-parse", ":" + path))) throw new IOException("Content transformed");
        }
        log.info("run={} step=COMMIT state=started", job.run());
        git(repo, null, "-c", "user.useConfigOnly=true", "-c", "user.name=" + commitName, "-c", "user.email=" + commitEmail,
                "commit", "-q", "-m", "feat: fix incident " + job.incident() + " with regression coverage");
        log.info("run={} step=COMMIT state=completed", job.run());
        log.info("run={} step=PUSH state=started", job.run());
        String token = token(job, true);
        git(repo, token, "push", "origin", "HEAD:refs/heads/" + job.branch());
        log.info("run={} step=PUSH state=completed", job.run());
        log.info("run={} step=OPEN_PR state=started", job.run());
        Pull pull = api.post().uri("/repos/" + job.repo() + "/pulls")
                .headers(h -> h.setBearerAuth(token))
                .body(Map.of("head", job.branch(), "base", job.base(),
                        "title", "Fix incident " + job.incident(),
                        "body", "Baseline exit " + proof.baseline() + ". Regression failed before the patch, "
                                + "then passed. Full suite passed. Please review both changes."))
                .retrieve().body(Pull.class);
        if (pull == null || pull.number() <= 0) throw new IOException("Missing pull request");
        log.info("run={} step=OPEN_PR state=completed pr={}", job.run(), pull.number());
        return pull;
    }

    static String git(Path repo, String token, String... args) throws IOException, InterruptedException, TimeoutException {
        var cmd = new ArrayList<>(List.of("git", "-c", "core.hooksPath=/dev/null", "-c", "http.followRedirects=false"));
        cmd.addAll(List.of(args));
        var builder = new ProcessBuilder(cmd).directory(repo.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        var env = builder.environment();
        env.clear();
        env.put("GIT_TERMINAL_PROMPT", "0");
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        if (token != null) {
            env.put("GIT_CONFIG_COUNT", "1");
            env.put("GIT_CONFIG_KEY_0", "http.https://github.com/.extraheader");
            env.put("GIT_CONFIG_VALUE_0", "Authorization: Basic " + Base64.getEncoder().encodeToString(
                    ("x-access-token:" + token).getBytes(StandardCharsets.UTF_8)));
        }
        Process process = builder.start();
        try {
            if (!process.waitFor(180, TimeUnit.SECONDS)) throw new TimeoutException("Git timed out");
            if (process.exitValue() != 0)
                throw new IOException("Git operation failed");
            return new String(process.getInputStream().readNBytes(2048), StandardCharsets.UTF_8).strip();
        } finally {
            process.destroyForcibly();
        }
    }
}
