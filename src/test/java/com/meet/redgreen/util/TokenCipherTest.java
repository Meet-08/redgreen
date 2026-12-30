package com.meet.redgreen.util;

import com.meet.redgreen.util.TokenCipher.TokenDecryptionException;
import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TokenCipherTest {

    private static String randomKeyBase64(int bytes) {
        byte[] key = new byte[bytes];
        for (int i = 0; i < bytes; i++) {
            key[i] = (byte) (i + 1);
        }
        return Base64.getEncoder().encodeToString(key);
    }

    @Test
    void rejectsMissingInvalidAndWrongLengthKeys() {
        assertThatThrownBy(() -> new TokenCipher(null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new TokenCipher("   ")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new TokenCipher("not-valid-base64!!!")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new TokenCipher(randomKeyBase64(16))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new TokenCipher(randomKeyBase64(31))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new TokenCipher(randomKeyBase64(33))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void encryptsWithVersionAndFreshRandomIvAndRoundTripsWithSessionAad() {
        TokenCipher cipher = new TokenCipher(randomKeyBase64(32));
        UUID sessionId = UUID.randomUUID();
        String token = "ghu_exampleSecretToken123";

        byte[] enc1 = cipher.encrypt(sessionId, token);
        byte[] enc2 = cipher.encrypt(sessionId, token);

        assertThat(enc1[0]).isEqualTo(TokenCipher.VERSION_1);
        assertThat(enc2[0]).isEqualTo(TokenCipher.VERSION_1);
        assertThat(enc1.length).isEqualTo(1 + 12 + token.length() + 16);
        assertThat(enc1).isNotEqualTo(enc2);
        assertThat(cipher.decrypt(sessionId, enc1)).isEqualTo(token);
        assertThat(cipher.decrypt(sessionId, enc2)).isEqualTo(token);
    }

    @Test
    void rejectsWrongSessionAadTamperedBytesBadVersionAndTruncatedPayload() {
        TokenCipher cipher = new TokenCipher(randomKeyBase64(32));
        UUID sessionA = UUID.randomUUID();
        UUID sessionB = UUID.randomUUID();
        String token = "ghr_singleUseRefreshToken999";

        byte[] encrypted = cipher.encrypt(sessionA, token);

        // Wrong AAD (ciphertext transplanted to another session row)
        assertThatThrownBy(() -> cipher.decrypt(sessionB, encrypted))
                .isInstanceOf(TokenDecryptionException.class)
                .hasMessageNotContaining(token);

        // Tampered ciphertext byte
        byte[] tamperedCiphertext = encrypted.clone();
        tamperedCiphertext[tamperedCiphertext.length - 1] ^= 0x01;
        assertThatThrownBy(() -> cipher.decrypt(sessionA, tamperedCiphertext))
                .isInstanceOf(TokenDecryptionException.class);

        // Tampered IV byte
        byte[] tamperedIv = encrypted.clone();
        tamperedIv[3] ^= 0x01;
        assertThatThrownBy(() -> cipher.decrypt(sessionA, tamperedIv))
                .isInstanceOf(TokenDecryptionException.class);

        // Unsupported version
        byte[] badVersion = encrypted.clone();
        badVersion[0] = 0x02;
        assertThatThrownBy(() -> cipher.decrypt(sessionA, badVersion))
                .isInstanceOf(TokenDecryptionException.class);

        // Truncated payload
        byte[] truncated = new byte[10];
        truncated[0] = TokenCipher.VERSION_1;
        assertThatThrownBy(() -> cipher.decrypt(sessionA, truncated))
                .isInstanceOf(TokenDecryptionException.class);
    }
}
