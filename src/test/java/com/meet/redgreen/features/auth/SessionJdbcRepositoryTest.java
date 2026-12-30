package com.meet.redgreen.features.auth;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SessionJdbcRepositoryTest {

    @Test
    void insertSessionWithTokensUsesOffsetDateTimeForTimestamptzParameters() {
        JdbcClient jdbcClient = mock(JdbcClient.class);
        JdbcClient.StatementSpec spec = mock(JdbcClient.StatementSpec.class);
        when(jdbcClient.sql(anyString())).thenReturn(spec);
        when(spec.param(anyString(), any())).thenReturn(spec);
        when(spec.update()).thenReturn(1);

        SessionJdbcRepository repo = new SessionJdbcRepository(jdbcClient);
        Instant now = Instant.parse("2026-12-30T14:43:53Z");
        Instant expiresAt = now.plusSeconds(3600);

        repo.insertSessionWithTokens(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "a".repeat(64),
                expiresAt,
                now,
                new byte[]{1, 2, 3},
                expiresAt,
                null,
                null
        );

        ArgumentCaptor<SqlParameterValue> expiresCaptor = ArgumentCaptor.forClass(SqlParameterValue.class);
        ArgumentCaptor<SqlParameterValue> refreshExpCaptor = ArgumentCaptor.forClass(SqlParameterValue.class);
        verify(spec).param(eq("expiresAt"), expiresCaptor.capture());
        verify(spec).param(eq("refreshTokenExpiresAt"), refreshExpCaptor.capture());

        assertThat(expiresCaptor.getValue().getSqlType()).isEqualTo(Types.TIMESTAMP_WITH_TIMEZONE);
        assertThat(expiresCaptor.getValue().getValue())
                .isInstanceOf(OffsetDateTime.class)
                .isEqualTo(OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC));
        assertThat(refreshExpCaptor.getValue().getSqlType()).isEqualTo(Types.TIMESTAMP_WITH_TIMEZONE);
        assertThat(refreshExpCaptor.getValue().getValue()).isNull();
    }
}
