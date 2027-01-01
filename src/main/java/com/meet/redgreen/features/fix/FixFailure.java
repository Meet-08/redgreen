package com.meet.redgreen.features.fix;

// Only these descriptions can cross the mail boundary. Never forward arbitrary error_reason text.
enum FixFailure {
    DISPATCH_TIMEOUT("Dispatch to worker", "The worker did not start the fix within one hour of approval."),
    CHECKOUT("The repository or requested revision could not be checked out. Check repository access and the commit SHA."),
    SANDBOX("The worker could not initialize the checkout. Check the manifest and worker logs."),
    NO_SOURCE("Select source files", "No eligible production source files were found under the configured source root."),
    RED_REJECTED("The Red agent exhausted its attempts without producing a valid regression test."),
    NOT_REPRODUCED("The test did not reproduce the expected failure within the allowed attempts."),
    GREEN_REJECTED("The Green agent exhausted its attempts without producing a valid source change."),
    REGRESSION_FAILED("The frozen regression test did not pass with the final patch."),
    SUITE_FAILED("The regression test passed but the full test suite did not pass with the final patch."),
    AGENT("The agent could not complete generation. Check the model deployment and tool configuration."),
    WORKER("The worker connection closed before verification completed. Check the worker logs for this run."),
    AUTHORIZATION("Authorize publication", "RedGreen could not confirm that this project and installation still permit publication."),
    PUBLISH("RedGreen could not confirm publication. Check GitHub for an existing branch or pull request before retrying."),
    INTERRUPTED("The backend interrupted the run before it finished."),
    TIMEOUT("The operation exceeded its time limit before returning a result."),
    EXPIRED("The run had no terminal result after three hours. The backend may have been interrupted."),
    UNKNOWN("RedGreen could not complete this step. Check the backend logs using the run ID.");

    final String step;
    final String reason;

    FixFailure(String reason) {
        this(null, reason);
    }

    FixFailure(String step, String reason) {
        this.step = step;
        this.reason = reason;
    }

    static FixFailure fromStored(String code) {
        if (code != null) {
            for (var value : values()) if (value.name().equals(code)) return value;
        }
        return UNKNOWN;
    }
}
