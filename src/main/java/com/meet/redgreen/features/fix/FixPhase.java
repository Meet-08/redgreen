package com.meet.redgreen.features.fix;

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

    interface Progress {
        void update(FixPhase phase, Integer attempt, Integer baseline);
    }
}
