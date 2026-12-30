package com.meet.redgreen.features.github;

import com.meet.redgreen.features.github.GitHubDtos.InstallationRecord;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

/**
 * JdbcClient queries reserved for operations that are simpler/safer with explicit SQL than
 * derived repository methods: race-safe FOR UPDATE installation upserts and join-table sync.
 */
@Repository
@RequiredArgsConstructor
public class GitHubInstallationJdbcRepository {

    private static final RowMapper<InstallationRecord> RECORD_MAPPER = (rs, rowNum) -> new InstallationRecord(
            rs.getObject("id", UUID.class),
            rs.getLong("installation_id"),
            rs.getLong("account_id"),
            rs.getString("account_login"),
            rs.getString("account_type"),
            rs.getString("status")
    );

    private final JdbcClient jdbcClient;

    /**
     * Idempotent upsert that preserves two invariants:
     * 1. A DELETED installation is never resurrected.
     * 2. Only the highest installation_id per account_id can remain non-DELETED
     *    (handles out-of-order reinstall webhooks and OAuth syncs against uq_github_installations_active_account).
     *
     * Acquires a transaction-scoped advisory lock keyed on account_id so concurrent first inserts
     * (where FOR UPDATE finds no rows) serialize cleanly instead of hitting unique violations.
     *
     * @return the persisted record, or empty if the incoming installation was ignored as stale.
     */
    @Transactional
    public Optional<InstallationRecord> upsertInstallation(
            long installationId,
            long accountId,
            String accountLogin,
            String accountType,
            String incomingStatus
    ) {
        jdbcClient.sql("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(:lockKey, 0))")
                .param("lockKey", "github_installations:account:" + accountId)
                .query(Integer.class)
                .single();

        Optional<InstallationRecord> existingOpt = jdbcClient.sql("""
                        SELECT id, installation_id, account_id, account_login, account_type, status
                        FROM github_installations
                        WHERE installation_id = :installationId
                        FOR UPDATE
                        """)
                .param("installationId", installationId)
                .query(RECORD_MAPPER)
                .optional();

        if (existingOpt.isPresent()) {
            InstallationRecord existing = existingOpt.get();
            if (GitHubInstallationRepository.STATUS_DELETED.equals(existing.status())) {
                return Optional.of(existing);
            }
            InstallationRecord updated = jdbcClient.sql("""
                            UPDATE github_installations
                            SET account_id = :accountId,
                                account_login = :accountLogin,
                                account_type = :accountType,
                                status = :status
                            WHERE id = :id
                            RETURNING id, installation_id, account_id, account_login, account_type, status
                            """)
                    .param("id", existing.id())
                    .param("accountId", accountId)
                    .param("accountLogin", accountLogin)
                    .param("accountType", accountType)
                    .param("status", incomingStatus)
                    .query(RECORD_MAPPER)
                    .single();
            return Optional.of(updated);
        }

        if (!GitHubInstallationRepository.STATUS_DELETED.equals(incomingStatus)) {
            Optional<InstallationRecord> activeForAccountOpt = jdbcClient.sql("""
                            SELECT id, installation_id, account_id, account_login, account_type, status
                            FROM github_installations
                            WHERE account_id = :accountId
                              AND status <> 'DELETED'
                            FOR UPDATE
                            """)
                    .param("accountId", accountId)
                    .query(RECORD_MAPPER)
                    .optional();

            if (activeForAccountOpt.isPresent()) {
                InstallationRecord activeForAccount = activeForAccountOpt.get();
                if (installationId < activeForAccount.installationId()) {
                    // Older installation arriving out of order — ignore as stale
                    return Optional.empty();
                }
                // Newer reinstall arrived before the old installation's deleted webhook — retire the older row first
                jdbcClient.sql("""
                                UPDATE github_installations
                                SET status = 'DELETED'
                                WHERE id = :id
                                """)
                        .param("id", activeForAccount.id())
                        .update();
            }
        }

        InstallationRecord inserted = jdbcClient.sql("""
                        INSERT INTO github_installations (installation_id, account_id, account_login, account_type, status)
                        VALUES (:installationId, :accountId, :accountLogin, :accountType, :status)
                        RETURNING id, installation_id, account_id, account_login, account_type, status
                        """)
                .param("installationId", installationId)
                .param("accountId", accountId)
                .param("accountLogin", accountLogin)
                .param("accountType", accountType)
                .param("status", incomingStatus)
                .query(RECORD_MAPPER)
                .single();
        return Optional.of(inserted);
    }

    @Transactional
    public void reconcileUserInstallations(UUID userId, Collection<UUID> syncedInstallationUuids) {
        if (syncedInstallationUuids.isEmpty()) {
            jdbcClient.sql("DELETE FROM user_github_installations WHERE user_id = :userId")
                    .param("userId", userId)
                    .update();
            return;
        }
        for (UUID installationUuid : syncedInstallationUuids) {
            jdbcClient.sql("""
                            INSERT INTO user_github_installations (user_id, installation_id, synced_at)
                            VALUES (:userId, :installationUuid, NOW())
                            ON CONFLICT (user_id, installation_id) DO UPDATE SET synced_at = NOW()
                            """)
                    .param("userId", userId)
                    .param("installationUuid", installationUuid)
                    .update();
        }
        jdbcClient.sql("""
                        DELETE FROM user_github_installations
                        WHERE user_id = :userId
                          AND installation_id NOT IN (:installationUuids)
                        """)
                .param("userId", userId)
                .param("installationUuids", syncedInstallationUuids)
                .update();
    }
}
