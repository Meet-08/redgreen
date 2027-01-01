package com.meet.redgreen.features.fix;

import com.meet.redgreen.error.AppException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class FixGitTest {
    @ParameterizedTest
    @ValueSource(strings = {"", " ", "bot", "bot@example.org\nextra", "Bot <bot@example.org>"})
    void rejectsMissingOrMalformedCommitEmail(String email) {
        assertThrows(AppException.BadRequest.class, () -> new FixGit(null, null, "Bot", email));
    }

    @Test void acceptsConfiguredIdentityAndRejectsControlCharacters() {
        assertDoesNotThrow(() -> new FixGit(null, null, "Team Bot", "fixes@example.org"));
        assertThrows(AppException.BadRequest.class, () -> new FixGit(null, null, "Team\nBot", "fixes@example.org"));
    }
}
