package com.meet.redgreen.util;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

/**
 * AES-256-GCM cipher for encrypting per-session GitHub user tokens (ghu_ / ghr_).
 * <p>
 * Format: {@code version (1 byte, 0x01) || iv (12 bytes) || ciphertext + tag (16 bytes)}.
 * <p>
 * AAD: canonical UTF-8 bytes of {@code sessionId} so a ciphertext copied to another session row
 * fails authentication deterministically.
 */
public final class TokenCipher {

    public static final byte VERSION_1 = 0x01;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int KEY_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int TAG_BYTES = TAG_BITS / Byte.SIZE;
    private static final int MIN_BLOB_BYTES = 1 + IV_BYTES + TAG_BYTES;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final SecretKeySpec secretKey;

    public TokenCipher(String base64Key) {
        if (base64Key == null || base64Key.isBlank()) {
            throw new IllegalStateException(
                    "app.token-encryption-key (APP_TOKEN_ENCRYPTION_KEY) must be a 32-byte base64-encoded key");
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(base64Key.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(
                    "app.token-encryption-key (APP_TOKEN_ENCRYPTION_KEY) is not valid base64");
        }
        try {
            if (decoded.length != KEY_BYTES) {
                throw new IllegalStateException(
                        "app.token-encryption-key (APP_TOKEN_ENCRYPTION_KEY) must decode to exactly 32 bytes");
            }
            this.secretKey = new SecretKeySpec(decoded, "AES");
        } finally {
            Arrays.fill(decoded, (byte) 0);
        }
    }

    public byte[] encrypt(UUID sessionId, String plaintext) {
        if (sessionId == null) {
            throw new IllegalArgumentException("sessionId is required");
        }
        if (plaintext == null || plaintext.isBlank()) {
            throw new IllegalArgumentException("plaintext token must not be blank");
        }

        byte[] iv = new byte[IV_BYTES];
        SECURE_RANDOM.nextBytes(iv);
        byte[] aad = sessionAad(sessionId);
        byte[] plaintextBytes = plaintext.getBytes(StandardCharsets.UTF_8);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad);
            byte[] cipherTextAndTag = cipher.doFinal(plaintextBytes);

            byte[] out = new byte[1 + IV_BYTES + cipherTextAndTag.length];
            out[0] = VERSION_1;
            System.arraycopy(iv, 0, out, 1, IV_BYTES);
            System.arraycopy(cipherTextAndTag, 0, out, 1 + IV_BYTES, cipherTextAndTag.length);
            return out;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Failed to encrypt token", e);
        } finally {
            Arrays.fill(plaintextBytes, (byte) 0);
            Arrays.fill(aad, (byte) 0);
        }
    }

    public String decrypt(UUID sessionId, byte[] blob) {
        if (sessionId == null) {
            throw new TokenDecryptionException("Session ID is required for token decryption");
        }
        if (blob == null || blob.length < MIN_BLOB_BYTES) {
            throw new TokenDecryptionException("Encrypted token payload is invalid or truncated");
        }
        if (blob[0] != VERSION_1) {
            throw new TokenDecryptionException("Unsupported encrypted token version");
        }

        byte[] iv = Arrays.copyOfRange(blob, 1, 1 + IV_BYTES);
        byte[] cipherTextAndTag = Arrays.copyOfRange(blob, 1 + IV_BYTES, blob.length);
        byte[] aad = sessionAad(sessionId);
        byte[] plaintextBytes = null;
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad);
            plaintextBytes = cipher.doFinal(cipherTextAndTag);
            String token = new String(plaintextBytes, StandardCharsets.UTF_8);
            if (token.isBlank()) {
                throw new TokenDecryptionException("Decrypted token is blank");
            }
            return token;
        } catch (GeneralSecurityException e) {
            throw new TokenDecryptionException("Failed to authenticate or decrypt token");
        } finally {
            if (plaintextBytes != null) {
                Arrays.fill(plaintextBytes, (byte) 0);
            }
            Arrays.fill(aad, (byte) 0);
            Arrays.fill(iv, (byte) 0);
        }
    }

    private static byte[] sessionAad(UUID sessionId) {
        return sessionId.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static final class TokenDecryptionException extends RuntimeException {
        public TokenDecryptionException(String message) {
            super(message);
        }
    }
}
