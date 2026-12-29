package com.meet.redgreen.util;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GitHubJwtUtilsTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void rejectsPkcs1KeyWithConversionGuidance() {
        String pkcs1Pem = """
                -----BEGIN RSA PRIVATE KEY-----
                MIIEowIBAAKCAQEAtest
                -----END RSA PRIVATE KEY-----
                """;
        assertThatThrownBy(() -> GitHubJwtUtils.parsePkcs8PrivateKey(pkcs1Pem))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PKCS#8")
                .hasMessageContaining("openssl pkcs8 -topk8 -inform PEM -outform PEM -nocrypt");
    }

    @Test
    void parsesPkcs8KeyAndSignsVerifiableRs256Jwt() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair keyPair = kpg.generateKeyPair();

        String pkcs8Pem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(keyPair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";

        Instant fixedNow = Instant.parse("2026-12-29T12:00:00Z");
        Clock fixedClock = Clock.fixed(fixedNow, ZoneOffset.UTC);

        GitHubJwtUtils jwtUtils = GitHubJwtUtils.fromPem(pkcs8Pem, fixedClock);
        String jwt = jwtUtils.createAppJwt(123456L);

        String[] parts = jwt.split("\\.");
        assertThat(parts).hasSize(3);

        JsonNode header = objectMapper.readTree(Base64.getUrlDecoder().decode(parts[0]));
        assertThat(header.get("alg").asString()).isEqualTo("RS256");
        assertThat(header.get("typ").asString()).isEqualTo("JWT");

        JsonNode payload = objectMapper.readTree(Base64.getUrlDecoder().decode(parts[1]));
        long iat = payload.get("iat").asLong();
        long exp = payload.get("exp").asLong();
        long iss = payload.get("iss").asLong();
        assertThat(iat).isEqualTo(fixedNow.getEpochSecond() - 60);
        assertThat(exp).isEqualTo(fixedNow.getEpochSecond() + 540);
        assertThat(exp - iat).isEqualTo(600);
        assertThat(iss).isEqualTo(123456L);

        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(keyPair.getPublic());
        verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertThat(verifier.verify(Base64.getUrlDecoder().decode(parts[2]))).isTrue();
    }
}
