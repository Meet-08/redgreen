package com.meet.redgreen.features.projects;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.time.Instant;
import java.util.UUID;

@Table("projects")
public record ProjectEntity(
        @Id UUID id,
        String slug,
        String name,
        String apiKeyPrefix,
        String apiKeyHash,
        String repoFullName,
        String defaultBranch,
        String alertEmail,
        String openobserveStream,
        boolean isActive,
        Instant createdAt,
        Instant updatedAt,
        UUID createdByUserId,
        UUID githubInstallationId,
        long githubRepoId
) {
}
