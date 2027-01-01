package com.meet.redgreen.features.fix;

import lombok.extern.slf4j.Slf4j;

import java.util.UUID;

public enum FixPhase {
    CHECKOUT(0, "Check out the repository"),
    SANDBOX(0, "Initialize the sandbox"),
    BASELINE(1, "Run baseline tests"),
    RED(2, "Generate a regression test"),
    REPRODUCE(2, "Reproduce the expected failure"),
    GREEN(3, "Generate a source patch"),
    REGRESSION(3, "Verify the frozen test"),
    SUITE(4, "Run the full test suite"),
    PUBLISH(5, "Publish the pull request");

    public final int step;
    public final String label;

    FixPhase(int step, String label) {
        this.step = step;
        this.label = label;
    }

    // Keep repository content, test diagnostics and agent responses out of operational logs.
    @Slf4j
    static final class Trace {
        private final UUID run;
        private final Progress progress;
        private FixPhase phase;
        private int attempt;
        private FixFailure failure;

        java.io.IOException stop(FixFailure reason) {
            failure = reason;
            return new java.io.IOException(reason.name());
        }

        FixFailure failure() {
            if (failure != null) return failure;
            return phase == RED || phase == GREEN ? FixFailure.AGENT : FixFailure.UNKNOWN;
        }

        java.io.IOException exhausted() {
            outcome("attempts_exhausted");
            return stop(switch (phase) {
                case RED -> FixFailure.RED_REJECTED;
                case REPRODUCE -> FixFailure.NOT_REPRODUCED;
                case GREEN -> FixFailure.GREEN_REJECTED;
                case REGRESSION -> FixFailure.REGRESSION_FAILED;
                case SUITE -> FixFailure.SUITE_FAILED;
                default -> FixFailure.UNKNOWN;
            });
        }

        Trace(UUID run, Progress progress) {
            this.run = run;
            this.progress = progress;
        }

        void update(FixPhase next, Integer number, Integer baseline) {
            phase = next;
            attempt = number == null ? 1 : number;
            log.info("run={} step={} attempt={} state=started", run, phase, attempt);
            progress.update(next, number, baseline);
        }

        void outcome(String state) {
            log.info("run={} step={} attempt={} state={}", run, phase, attempt, state);
        }

        void result(String state, int exit) {
            log.info("run={} step={} attempt={} state={} exit={}", run, phase, attempt, state, exit);
        }

        void frozen() {
            log.info("run={} step=FREEZE_TEST state=completed", run);
        }
    }

    interface Progress {
        void update(FixPhase phase, Integer attempt, Integer baseline);
    }
}
