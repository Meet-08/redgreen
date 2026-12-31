package com.meet.redgreen.features.projects;

import com.meet.redgreen.features.projects.ProjectDtos.ProjectSummary;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Explicit JdbcClient queries for projects:
 * - INSERT omits id/is_active/created_at/updated_at so PostgreSQL defaults fire cleanly.
 * - Read queries omit api_key_hash (least privilege).
 * - Deactivation updates never delete incident history.
 */
@Repository
@RequiredArgsConstructor
public class ProjectJdbcRepository {

    private static final String SUMMARY_COLUMNS = """
            id,
            slug,
            name,
            api_key_prefix,
            github_installation_id,
            github_repo_id,
            repo_full_name,
            default_branch,
            alert_email,
            openobserve_stream,
            is_active,
            created_by_user_id,
            created_at,
            updated_at
            """;

    private static final RowMapper<ProjectSummary> SUMMARY_MAPPER = (rs, rowNum) -> {
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        OffsetDateTime updatedAt = rs.getObject("updated_at", OffsetDateTime.class);
        return new ProjectSummary(
                rs.getObject("id", UUID.class),
                rs.getString("slug"),
                rs.getString("name"),
                rs.getString("api_key_prefix"),
                rs.getObject("github_installation_id", UUID.class),
                rs.getLong("github_repo_id"),
                rs.getString("repo_full_name"),
                rs.getString("default_branch"),
                rs.getString("alert_email"),
                rs.getString("openobserve_stream"),
                rs.getBoolean("is_active"),
                rs.getObject("created_by_user_id", UUID.class),
                createdAt == null ? null : createdAt.toInstant(),
                updatedAt == null ? null : updatedAt.toInstant()
        );
    };

    private final JdbcClient jdbcClient;

    public ProjectSummary insertProject(
            String slug,
            String name,
            String apiKeyPrefix,
            String apiKeyHash,
            UUID githubInstallationId,
            long githubRepoId,
            String repoFullName,
            String defaultBranch,
            String alertEmail,
            String openobserveStream,
            UUID createdByUserId
    ) {
        return jdbcClient.sql("""
                        INSERT INTO projects (
                            slug,
                            name,
                            api_key_prefix,
                            api_key_hash,
                            github_installation_id,
                            github_repo_id,
                            repo_full_name,
                            default_branch,
                            alert_email,
                            openobserve_stream,
                            created_by_user_id
                        )
                        VALUES (
                            :slug,
                            :name,
                            :apiKeyPrefix,
                            :apiKeyHash,
                            :githubInstallationId,
                            :githubRepoId,
                            :repoFullName,
                            :defaultBranch,
                            :alertEmail,
                            :openobserveStream,
                            :createdByUserId
                        )
                        RETURNING\s""" + SUMMARY_COLUMNS)
                .param("slug", slug)
                .param("name", name)
                .param("apiKeyPrefix", apiKeyPrefix)
                .param("apiKeyHash", apiKeyHash)
                .param("githubInstallationId", githubInstallationId)
                .param("githubRepoId", githubRepoId)
                .param("repoFullName", repoFullName)
                .param("defaultBranch", defaultBranch)
                .param("alertEmail", alertEmail)
                .param("openobserveStream", openobserveStream)
                .param("createdByUserId", createdByUserId)
                .query(SUMMARY_MAPPER)
                .single();
    }

    public List<ProjectSummary> findSummariesByCreatedByUserId(UUID userId) {
        return jdbcClient.sql("""
                        SELECT\s""" + SUMMARY_COLUMNS + """
                        FROM projects
                        WHERE created_by_user_id = :userId
                        ORDER BY created_at DESC
                        """)
                .param("userId", userId)
                .query(SUMMARY_MAPPER)
                .list();
    }

    public Optional<ProjectSummary> findSummaryByIdAndCreatedByUserId(UUID projectId, UUID userId) {
        return jdbcClient.sql("""
                        SELECT\s""" + SUMMARY_COLUMNS + """
                        FROM projects
                        WHERE id = :projectId
                          AND created_by_user_id = :userId
                        """)
                .param("projectId", projectId)
                .param("userId", userId)
                .query(SUMMARY_MAPPER)
                .optional();
    }

    /**
     * Narrow lookup for internal OTLP stream resolution.
     * Keeps api_key_hash out of general project summary queries.
     */
    public Optional<String> findActiveStreamByApiKeyHash(String apiKeyHash) {
        return jdbcClient.sql("""
                        SELECT openobserve_stream
                        FROM projects
                        WHERE api_key_hash = :apiKeyHash
                          AND is_active = TRUE
                        """)
                .param("apiKeyHash", apiKeyHash)
                .query(String.class)
                .optional();
    }

    /**
     * Narrow lookup for error ingestion authenticated by X-RedGreen-Key.
     * Keeps api_key_hash out of general project summary queries.
     */
    public Optional<ActiveIngestionProject> findActiveForIngestionByApiKeyHash(String apiKeyHash) {
        return jdbcClient.sql("""
                        SELECT id, openobserve_stream, alert_email
                        FROM projects
                        WHERE api_key_hash = :apiKeyHash
                          AND is_active = TRUE
                        """)
                .param("apiKeyHash", apiKeyHash)
                .query((rs, rowNum) -> new ActiveIngestionProject(
                        rs.getObject("id", UUID.class),
                        rs.getString("openobserve_stream"),
                        rs.getString("alert_email")
                ))
                .optional();
    }

    public record ActiveIngestionProject(UUID id, String openobserveStream, String alertEmail) {
    }

    public int rotateApiKey(UUID projectId, UUID userId, String apiKeyPrefix, String apiKeyHash) {
        return jdbcClient.sql("""
                        UPDATE projects
                        SET api_key_prefix = :apiKeyPrefix,
                            api_key_hash = :apiKeyHash
                        WHERE id = :projectId
                          AND created_by_user_id = :userId
                          AND is_active = TRUE
                        """)
                .param("projectId", projectId)
                .param("userId", userId)
                .param("apiKeyPrefix", apiKeyPrefix)
                .param("apiKeyHash", apiKeyHash)
                .update();
    }

    public int deactivateByIdAndCreatedByUserId(UUID projectId, UUID userId) {
        return jdbcClient.sql("""
                        UPDATE projects
                        SET is_active = FALSE
                        WHERE id = :projectId
                          AND created_by_user_id = :userId
                          AND is_active = TRUE
                        """)
                .param("projectId", projectId)
                .param("userId", userId)
                .update();
    }

    public int deleteInactiveByIdAndCreatedByUserId(UUID projectId, UUID userId) {
        return jdbcClient.sql("""
                        DELETE FROM projects
                        WHERE id = :projectId
                          AND created_by_user_id = :userId
                          AND is_active = FALSE
                        """)
                .param("projectId", projectId)
                .param("userId", userId)
                .update();
    }

    public record LinkedInstallationState(String status, long repoRemovalVersion) {
    }

    public void lockInstallationForProjects(UUID installationUuid) {
        jdbcClient.sql("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(:lockKey, 0))")
                .param("lockKey", "github_installations:projects:" + installationUuid)
                .query(Integer.class)
                .single();
    }

    public Optional<LinkedInstallationState> findLinkedInstallationState(UUID userId, UUID installationUuid) {
        return jdbcClient.sql("""
                        SELECT gi.status, gi.repo_removal_version
                        FROM user_github_installations ugi
                        JOIN github_installations gi ON gi.id = ugi.installation_id
                        WHERE ugi.user_id = :userId
                          AND gi.id = :installationUuid
                          AND gi.status <> 'DELETED'
                        """)
                .param("userId", userId)
                .param("installationUuid", installationUuid)
                .query((rs, rowNum) -> new LinkedInstallationState(
                        rs.getString("status"),
                        rs.getLong("repo_removal_version")
                ))
                .optional();
    }

    public int bumpRepoRemovalVersion(UUID installationUuid) {
        return jdbcClient.sql("""
                        UPDATE github_installations
                        SET repo_removal_version = repo_removal_version + 1
                        WHERE id = :installationUuid
                        """)
                .param("installationUuid", installationUuid)
                .update();
    }

    public int deactivateByInstallationId(UUID installationUuid) {
        return jdbcClient.sql("""
                        UPDATE projects
                        SET is_active = FALSE
                        WHERE github_installation_id = :installationUuid
                          AND is_active = TRUE
                        """)
                .param("installationUuid", installationUuid)
                .update();
    }

    public int deactivateByInstallationIdAndRepoIds(UUID installationUuid, Collection<Long> githubRepoIds) {
        if (githubRepoIds == null || githubRepoIds.isEmpty()) {
            return 0;
        }
        return jdbcClient.sql("""
                        UPDATE projects
                        SET is_active = FALSE
                        WHERE github_installation_id = :installationUuid
                          AND github_repo_id IN (:githubRepoIds)
                          AND is_active = TRUE
                        """)
                .param("installationUuid", installationUuid)
                .param("githubRepoIds", githubRepoIds)
                .update();
    }
}
