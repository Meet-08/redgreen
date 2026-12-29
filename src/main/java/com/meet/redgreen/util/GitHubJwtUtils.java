package com.meet.redgreen.util;

import com.meet.redgreen.config.AppProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;

@Component
public class GitHubJwtUtils {

    private static final String PKCS1_HEADER = "BEGIN RSA PRIVATE KEY";
    private static final String PKCS8_HEADER = "-----BEGIN PRIVATE KEY-----";
    private static final String PKCS8_FOOTER = "-----END PRIVATE KEY-----";
    private static final String JWT_HEADER_JSON = "{\"alg\":\"RS256\",\"typ\":\"JWT\"}";
    private static final Base64.Encoder BASE64_URL = Base64.getUrlEncoder().withoutPadding();
    private static final String ENCODED_HEADER = BASE64_URL.encodeToString(JWT_HEADER_JSON.getBytes(StandardCharsets.UTF_8));

    private final PrivateKey privateKey;
    private final Clock clock;

    @Autowired
    public GitHubJwtUtils(AppProperties properties) {
        this(loadPrivateKeyFromProperties(properties.github()), Clock.systemUTC());
    }

    public GitHubJwtUtils(PrivateKey privateKey, Clock clock) {
        if (privateKey == null) {
            throw new IllegalArgumentException("privateKey must not be null");
        }
        this.privateKey = privateKey;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public static GitHubJwtUtils fromPem(String pem, Clock clock) {
        return new GitHubJwtUtils(parsePkcs8PrivateKey(pem), clock);
    }

    public String createAppJwt(long appId) {
        long nowEpoch = Instant.now(clock).getEpochSecond();
        long iat = nowEpoch - 60;
        long exp = nowEpoch + 540;
        String payloadJson = "{\"iat\":" + iat + ",\"exp\":" + exp + ",\"iss\":" + appId + "}";
        String encodedPayload = BASE64_URL.encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
        String signingInput = ENCODED_HEADER + "." + encodedPayload;
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(privateKey);
            signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            String encodedSig = BASE64_URL.encodeToString(signature.sign());
            return signingInput + "." + encodedSig;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Failed to sign GitHub App JWT", e);
        }
    }

    static PrivateKey loadPrivateKeyFromProperties(AppProperties.GitHub github) {
        String pem;
        if (github.privateKeyPath() != null && !github.privateKeyPath().isBlank()) {
            Path path = Path.of(github.privateKeyPath());
            try {
                pem = Files.readString(path, StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalStateException("Failed to read GitHub App private key file: " + path, e);
            }
        } else if (github.privateKeyBase64() != null && !github.privateKeyBase64().isBlank()) {
            try {
                byte[] decoded = Base64.getMimeDecoder().decode(github.privateKeyBase64());
                pem = new String(decoded, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("GITHUB_APP_PRIVATE_KEY_BASE64 is not valid Base64", e);
            }
        } else {
            throw new IllegalStateException(
                    "Configure either GITHUB_APP_PRIVATE_KEY_PATH or GITHUB_APP_PRIVATE_KEY_BASE64");
        }
        return parsePkcs8PrivateKey(pem);
    }

    public static PrivateKey parsePkcs8PrivateKey(String pem) {
        if (pem == null || pem.isBlank()) {
            throw new IllegalStateException("GitHub App private key is blank");
        }
        if (pem.contains(PKCS1_HEADER)) {
            throw new IllegalStateException(
                    "PKCS#1 RSA private key detected (BEGIN RSA PRIVATE KEY). Convert it to PKCS#8 with: "
                            + "openssl pkcs8 -topk8 -inform PEM -outform PEM -nocrypt -in key.pem -out key-pkcs8.pem");
        }
        if (!pem.contains(PKCS8_HEADER) || !pem.contains(PKCS8_FOOTER)) {
            throw new IllegalStateException(
                    "Invalid GitHub App private key format: expected PKCS#8 PEM (-----BEGIN PRIVATE KEY-----)");
        }
        String body = pem
                .replace(PKCS8_HEADER, "")
                .replace(PKCS8_FOOTER, "")
                .replaceAll("\\s+", "");
        byte[] der;
        try {
            der = Base64.getDecoder().decode(body);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Invalid Base64 content inside PKCS#8 private key", e);
        }
        try {
            KeyFactory keyFactory = KeyFactory.getInstance("RSA");
            return keyFactory.generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Failed to parse PKCS#8 RSA private key", e);
        }
    }
}
