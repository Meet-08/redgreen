package com.meet.redgreen.features.sandbox;

import com.meet.redgreen.error.AppException;
import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

@RequiredArgsConstructor
public class FixVerification {
    private static final Semaphore SLOT = new Semaphore(1);
    private final AgentConfigParser parser;
    private final DockerSandbox sandbox;
    private final RunApproval approval;

    public interface Changes {
        void addRegressionTest();
        void applyPatch();
    }

    public enum Outcome { NOT_REPRODUCED, REGRESSION_FAILED, SUITE_FAILED, PASSED }

    public record Result(Outcome outcome, int baseline, int red, Integer green, Integer suite) {}

    // Called by the trusted worker after approval. Changes mutate only its disposable checkout.
    public Result verify(UUID projectId, Path checkout, String selector, Changes changes) {
        return verify(projectId, checkout, selector, () -> {
            changes.addRegressionTest();
            return checkout;
        }, () -> {
            changes.applyPatch();
            return checkout;
        });
    }

    Result verify(UUID projectId, Path checkout, String selector, Supplier<Path> regression, Supplier<Path> patch) {
        if (!SLOT.tryAcquire()) throw new AppException.Conflict("Sandbox worker busy");
        try {
            return run(projectId, checkout, selector, regression, patch);
        } finally {
            SLOT.release();
        }
    }

    private Result run(UUID projectId, Path checkout, String selector, Supplier<Path> regression, Supplier<Path> patch) {
        if (selector == null || selector.isBlank() || selector.length() > 1024
                || selector.stripLeading().startsWith("-") || selector.chars().anyMatch(Character::isISOControl)) {
            throw new AppException.BadRequest("Invalid test selector");
        }
        var config = read(checkout.resolve("red-green.agent.yml"));
        approval.claim(projectId);
        int baseline = sandbox.test(config, checkout, null);
        int red = sandbox.test(config, regression.get(), selector);
        if (red == 0) return new Result(Outcome.NOT_REPRODUCED, baseline, red, null, null);
        Path fixed = patch.get();
        int green = sandbox.test(config, fixed, selector);
        if (green != 0) return new Result(Outcome.REGRESSION_FAILED, baseline, red, green, null);
        int suite = sandbox.test(config, fixed, null);
        return new Result(suite == 0 ? Outcome.PASSED : Outcome.SUITE_FAILED, baseline, red, green, suite);
    }

    private AgentConfig read(Path file) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new AppException.BadRequest("Missing red-green.agent.yml");
        }
        try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            var bytes = stream.readNBytes(AgentConfigParser.MAX_BYTES + 1);
            if (bytes.length > AgentConfigParser.MAX_BYTES) throw new AppException.BadRequest("Manifest too large");
            return parser.parse(new String(bytes, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw DockerCli.failure("manifest read");
        }
    }
}
