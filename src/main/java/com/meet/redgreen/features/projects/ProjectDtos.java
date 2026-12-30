package com.meet.redgreen.features.projects;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ProjectDtos {

    public record CreateProjectRequest(
            UUID installationId,
            Long githubRepoId,
            String name,
            String slug,
            String alertEmail
    ) {
    }

    public record ProjectSummary(
            UUID id,
            String slug,
            String name,
            String apiKeyPrefix,
            UUID githubInstallationId,
            long githubRepoId,
            String repoFullName,
            String defaultBranch,
            String alertEmail,
            String openobserveStream,
            boolean isActive,
            UUID createdByUserId,
            Instant createdAt,
            Instant updatedAt
    ) {
    }

    public record ProjectCreatedResponse(
            ProjectSummary project,
            String apiKey
    ) {
        @Override
        public String toString() {
            return "ProjectCreatedResponse[projectId=" + (project == null ? null : project.id())
                    + ", apiKey=[REDACTED]]";
        }
    }

    public record RotateKeyResponse(
            UUID projectId,
            String apiKeyPrefix,
            String apiKey
    ) {
        @Override
        public String toString() {
            return "RotateKeyResponse[projectId=" + projectId
                    + ", apiKeyPrefix=" + apiKeyPrefix
                    + ", apiKey=[REDACTED]]";
        }
    }
}
