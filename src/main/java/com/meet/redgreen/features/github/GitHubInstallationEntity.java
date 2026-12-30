package com.meet.redgreen.features.github;

import com.meet.redgreen.features.github.GitHubDtos.InstallationRecord;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.time.Instant;
import java.util.UUID;

@Table("github_installations")
public record GitHubInstallationEntity(
        @Id UUID id,
        long installationId,
        long accountId,
        String accountLogin,
        String accountType,
        String status,
        Instant createdAt,
        Instant updatedAt
) {
    public InstallationRecord toRecord() {
        return new InstallationRecord(id, installationId, accountId, accountLogin, accountType, status);
    }
}
