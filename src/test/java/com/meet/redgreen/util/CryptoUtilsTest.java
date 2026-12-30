package com.meet.redgreen.util;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class CryptoUtilsTest {

    @Test
    void sha256HexReturnsLowercase64Hex() {
        String digest = CryptoUtils.sha256Hex("hello");
        assertThat(digest)
                .hasSize(64)
                .isEqualTo("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824")
                .matches("^[0-9a-f]{64}$");
    }

    @Test
    void pkceChallengeS256MatchesRfc7636Vector() {
        // RFC 7636 Appendix B test vector
        String verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
        String expected = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";
        assertThat(CryptoUtils.pkceChallengeS256(verifier)).isEqualTo(expected);
    }

    @Test
    void verifyGitHubSignaturePassesOnValidAndUpperHexAndRejectsInvalid() {
        String secret = "webhook-secret-123";
        byte[] body = "{\"action\":\"created\"}".getBytes(StandardCharsets.UTF_8);
        String hex = CryptoUtils.hmacSha256Hex(secret, body);

        assertThat(CryptoUtils.verifyGitHubSignature(secret, body, "sha256=" + hex)).isTrue();
        assertThat(CryptoUtils.verifyGitHubSignature(secret, body, "sha256=" + hex.toUpperCase())).isTrue();
        assertThat(CryptoUtils.verifyGitHubSignature(secret, body, "sha1=" + hex)).isFalse();
        assertThat(CryptoUtils.verifyGitHubSignature(secret, body, hex)).isFalse();
        assertThat(CryptoUtils.verifyGitHubSignature(secret, body, "sha256=deadbeef")).isFalse();
        assertThat(CryptoUtils.verifyGitHubSignature(secret, body, "sha256=" + "0".repeat(64))).isFalse();
        assertThat(CryptoUtils.verifyGitHubSignature("wrong-secret", body, "sha256=" + hex)).isFalse();
        assertThat(CryptoUtils.verifyGitHubSignature(secret, body, null)).isFalse();
    }

    @Test
    void randomTokenBase64UrlIsUrlSafeWithoutPadding() {
        String t1 = CryptoUtils.randomTokenBase64Url(32);
        String t2 = CryptoUtils.randomTokenBase64Url(32);
        assertThat(t1).hasSize(43).doesNotContain("=").doesNotContain("+").doesNotContain("/");
        assertThat(t1).isNotEqualTo(t2);
    }

    @Test
    void constantTimeEqualsHandlesNulls() {
        assertThat(CryptoUtils.constantTimeEquals("abc", "abc")).isTrue();
        assertThat(CryptoUtils.constantTimeEquals("abc", "abd")).isFalse();
        assertThat(CryptoUtils.constantTimeEquals(null, "abc")).isFalse();
        assertThat(CryptoUtils.constantTimeEquals("abc", null)).isFalse();
    }
}
