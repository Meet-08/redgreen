package com.meet.redgreen.features.triage;

import com.meet.redgreen.features.fix.FixDispatcher;
import org.springframework.beans.factory.annotation.Autowired;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "redgreen.worker.approvals-directory")
@Slf4j
class RunApprovalPublisher {
    private final JdbcClient db;
    private final Path directory;
    @Autowired(required = false)
    private FixDispatcher dispatcher;

    RunApprovalPublisher(JdbcClient db, @Value("${redgreen.worker.approvals-directory}") Path directory) {
        this.db = db;
        this.directory = directory;
    }

    // One committed approval token row supplies one run ID. Never export the email token or its hash.
    @Scheduled(fixedDelay = 30000)
    void publish() {
        db.sql("""
                SELECT t.id, t.incident_id, i.project_id, t.used_at
                FROM approval_tokens t
                JOIN incidents i ON i.id = t.incident_id
                JOIN projects p ON p.id = i.project_id
                JOIN github_installations g ON g.id = p.github_installation_id
                WHERE t.action = 'APPROVE' AND t.used_at IS NOT NULL AND t.used_at < t.expires_at
                  AND t.used_at > now() - interval '1 hour' AND i.status = 'APPROVED'
                  AND p.is_active AND g.status = 'ACTIVE' AND t.sent_to_email = p.alert_email
                  AND NOT EXISTS (SELECT 1 FROM fix_runs f WHERE f.triggered_by_token_id = t.id)
                """).query((rs, row) -> new Grant(rs.getObject("id", UUID.class),
                rs.getObject("incident_id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getObject("used_at", OffsetDateTime.class).toInstant())).list().forEach(grant -> {
            try {
                grant.write(directory);
                if (dispatcher != null) dispatcher.submit(grant.run());
            } catch (IOException e) {
                log.error("Could not publish approval for run {} ({})", grant.run(), e.getClass().getSimpleName());
            }
        });
    }

    record Grant(UUID run, UUID incident, UUID project, Instant approvedAt) {
        void write(Path directory) throws IOException {
            Path target = directory.resolve(run.toString());
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return;
            Path temp = Files.createTempFile(directory, ".pending-", ".tmp");
            try {
                Files.writeString(temp, run + "\n" + incident + "\n" + project + "\n" + approvedAt.getEpochSecond() + "\n");
                if (Files.getFileStore(directory).supportsFileAttributeView("posix")) {
                    Files.setPosixFilePermissions(temp, PosixFilePermissions.fromString("rw-r-----"));
                }
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
                log.info("run={} incident={} step=APPROVAL_GRANT state=published", run, incident);
            } finally {
                Files.deleteIfExists(temp);
            }
        }
    }
}
