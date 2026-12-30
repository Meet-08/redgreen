package com.meet.redgreen.features.github;

import com.meet.redgreen.features.auth.AuthDtos.InstallationSummary;
import com.meet.redgreen.features.github.GitHubDtos.InstallationRecord;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.ListCrudRepository;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GitHubInstallationRepository extends ListCrudRepository<GitHubInstallationEntity, UUID> {

    String STATUS_ACTIVE = "ACTIVE";
    String STATUS_SUSPENDED = "SUSPENDED";
    String STATUS_DELETED = "DELETED";

    Optional<GitHubInstallationEntity> findByInstallationId(long installationId);

    @Query("""
            SELECT gi.id, gi.installation_id, gi.account_id, gi.account_login, gi.account_type, gi.status
            FROM user_github_installations ugi
            JOIN github_installations gi ON gi.id = ugi.installation_id
            WHERE ugi.user_id = :userId
              AND gi.status IN ('ACTIVE', 'SUSPENDED')
            ORDER BY gi.account_login ASC
            """)
    List<InstallationSummary> findLinkedByUserId(@Param("userId") UUID userId);

    @Query("""
            SELECT gi.id, gi.installation_id, gi.account_id, gi.account_login, gi.account_type, gi.status
            FROM user_github_installations ugi
            JOIN github_installations gi ON gi.id = ugi.installation_id
            WHERE ugi.user_id = :userId
              AND gi.id = :installationUuid
              AND gi.status <> 'DELETED'
            """)
    Optional<InstallationRecord> findLinkedByUserIdAndId(
            @Param("userId") UUID userId,
            @Param("installationUuid") UUID installationUuid
    );

    @Modifying
    @Query("""
            UPDATE github_installations
            SET status = :status
            WHERE installation_id = :installationId
              AND status <> 'DELETED'
            """)
    int updateStatusIfNotDeleted(@Param("installationId") long installationId, @Param("status") String status);

    @Modifying
    @Query("""
            DELETE FROM user_github_installations
            WHERE user_id = :userId
              AND installation_id = :installationUuid
            """)
    int deleteUserLink(@Param("userId") UUID userId, @Param("installationUuid") UUID installationUuid);
}
