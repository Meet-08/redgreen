package com.meet.redgreen.features.github;

import com.meet.redgreen.features.github.GitHubDtos.InstallationRecord;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GitHubInstallationJdbcRepositoryTest {

    @Test
    void upsertInstallationAcquiresAccountAdvisoryLockBeforeForUpdateAndInsert() {
        JdbcClient jdbcClient = mock(JdbcClient.class);

        JdbcClient.StatementSpec lockSpec = mock(JdbcClient.StatementSpec.class);
        JdbcClient.MappedQuerySpec<Integer> lockQuery = mock(JdbcClient.MappedQuerySpec.class);
        when(jdbcClient.sql(contains("pg_advisory_xact_lock"))).thenReturn(lockSpec);
        when(lockSpec.param(eq("lockKey"), eq("github_installations:account:456"))).thenReturn(lockSpec);
        when(lockSpec.query(Integer.class)).thenReturn(lockQuery);
        when(lockQuery.single()).thenReturn(1);

        JdbcClient.StatementSpec byInstallSpec = mock(JdbcClient.StatementSpec.class);
        JdbcClient.MappedQuerySpec<InstallationRecord> byInstallQuery = mock(JdbcClient.MappedQuerySpec.class);
        when(jdbcClient.sql(contains("WHERE installation_id = :installationId"))).thenReturn(byInstallSpec);
        when(byInstallSpec.param(eq("installationId"), eq(123L))).thenReturn(byInstallSpec);
        when(byInstallSpec.query(any(RowMapper.class))).thenReturn(byInstallQuery);
        when(byInstallQuery.optional()).thenReturn(Optional.empty());

        JdbcClient.StatementSpec byAccountSpec = mock(JdbcClient.StatementSpec.class);
        JdbcClient.MappedQuerySpec<InstallationRecord> byAccountQuery = mock(JdbcClient.MappedQuerySpec.class);
        when(jdbcClient.sql(contains("WHERE account_id = :accountId"))).thenReturn(byAccountSpec);
        when(byAccountSpec.param(eq("accountId"), eq(456L))).thenReturn(byAccountSpec);
        when(byAccountSpec.query(any(RowMapper.class))).thenReturn(byAccountQuery);
        when(byAccountQuery.optional()).thenReturn(Optional.empty());

        InstallationRecord expected = new InstallationRecord(
                UUID.randomUUID(), 123L, 456L, "acme", "ORGANIZATION", "ACTIVE"
        );
        JdbcClient.StatementSpec insertSpec = mock(JdbcClient.StatementSpec.class);
        JdbcClient.MappedQuerySpec<InstallationRecord> insertQuery = mock(JdbcClient.MappedQuerySpec.class);
        when(jdbcClient.sql(contains("INSERT INTO github_installations"))).thenReturn(insertSpec);
        when(insertSpec.param(anyString(), any())).thenReturn(insertSpec);
        when(insertSpec.query(any(RowMapper.class))).thenReturn(insertQuery);
        when(insertQuery.single()).thenReturn(expected);

        GitHubInstallationJdbcRepository repo = new GitHubInstallationJdbcRepository(jdbcClient);
        Optional<InstallationRecord> result = repo.upsertInstallation(123L, 456L, "acme", "ORGANIZATION", "ACTIVE");

        assertThat(result).contains(expected);

        InOrder order = inOrder(jdbcClient);
        order.verify(jdbcClient).sql(contains("pg_advisory_xact_lock"));
        order.verify(jdbcClient).sql(contains("WHERE installation_id = :installationId"));
        order.verify(jdbcClient).sql(contains("WHERE account_id = :accountId"));
        order.verify(jdbcClient).sql(contains("INSERT INTO github_installations"));
    }
}
