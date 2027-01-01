package com.meet.redgreen.features.triage;

import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.incidents.IncidentJdbcRepository;
import com.meet.redgreen.features.incidents.IncidentService;
import com.meet.redgreen.features.openobserve.OpenObserveClient;
import com.meet.redgreen.util.CryptoUtils;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import gg.jte.ContentType;
import gg.jte.TemplateEngine;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TriageTest {
    @Test
    void retriesMissingOrIncompleteAnalysisWithoutSendingMail() {
        var jobs = mock(TriageJdbcRepository.class);
        var job = mock(TriageJdbcRepository.Job.class);
        when(job.logs()).thenReturn("recent logs pwd=oldValue");
        when(job.stack()).thenReturn("stack");
        var builder = mock(ChatClient.Builder.class, RETURNS_DEEP_STUBS);
        when(builder.build().prompt().system(anyString()).user(anyString()).call().entity(TriageWorker.Analysis.class))
                .thenReturn(null, new TriageWorker.Analysis(" ", "cause", null, null),
                        new TriageWorker.Analysis("summary", null, null, null));
        var app = mock(AppProperties.class);
        when(app.backendBaseUrl()).thenReturn("http://localhost:8080");
        var sender = mock(JavaMailSenderImpl.class);
        var worker = new TriageWorker(jobs, mock(OpenObserveClient.class), builder, sender,
                mock(TransactionTemplate.class), app, mock(TemplateEngine.class), "test@example.test", "localhost");

        for (int attempt = 1; attempt <= 3; attempt++) {
            worker.process(job);
            verify(jobs, times(attempt)).retry(job);
        }
        verify(builder.build().prompt().system(anyString()), times(3))
                .user("Stack:\nstack\nLogs:\nrecent logs [REDACTED]");
        verify(jobs, never()).saveAnalysis(any(), any());
        verifyNoInteractions(sender);
    }

    @ParameterizedTest
    @CsvSource({"APPROVE,Approve fix,Fix approved", "DISMISS,Dismiss incident,Incident dismissed"})
    void getOnlyConfirmsAndPostConsumesTheDigest(String action, String title, String result) throws Exception {
        var repository = mock(ApprovalJdbcRepository.class);
        var templates = TemplateEngine.createPrecompiled(ContentType.Html);
        var mvc = MockMvcBuilders.standaloneSetup(new ApprovalController(repository, templates))
                .setCustomArgumentResolvers(new org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver())
                .build();
        String token = CryptoUtils.randomTokenBase64Url(32);
        String hash = CryptoUtils.sha256Hex(token);
        String path = "/api/v1/approvals/" + token;
        var decision = new ApprovalJdbcRepository.Decision(UUID.randomUUID(), UUID.randomUUID(), "test/<demo>", action);
        when(repository.preview(hash, null)).thenReturn(decision);
        when(repository.consume(hash, null)).thenReturn(decision);
        mvc.perform(get(path)).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Referrer-Policy", "strict-origin"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(title)))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("test/&lt;demo&gt;")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("<form method=\"post\">")));
        verify(repository, never()).consume(any(), any());
        mvc.perform(post(path)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString(result)))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("<form"))));
        verify(repository).consume(hash, null);
    }

    @Test
    void redactsCredentialFieldsRegardlessOfSuffixOrAssignmentStyle() {
        assertEquals("[REDACTED]", TriageWorker.clean("secret_key: hunter2"));
        for (String key : List.of("secret_key", "SECRET-KEY", "secret.key", "secretKey", "secret key", "secret access key",
                "aws_secret_access_key", "clientSecretV2", "token_backup_2", "apiKeyProduction",
                "db.password.current", "private_key_pem", "session.id.raw", "pwd_custom", "credentials")) {
            for (String assignment : List.of(key + ":hunter2", key + " \t: 'hunter2 with spaces'",
                    key + "=hunter2", "{\"" + key + "\":\"hunter2\"}", "'" + key + "': hunter2",
                    "{\\\"" + key + "\\\":\\\"hunter2\\\"}")) {
                assertFalse(TriageWorker.clean("status=failed " + assignment).contains("hunter2"), key);
            }
        }
    }

    @Test
    void preservesExceptionNamesAndStackLocationsWhileScrubbingAssignments() {
        for (String line : List.of(
                "TokenExpiredException: token has expired",
                "Caused by: com.example.BadCredentialsException: login failed",
                "com.example.InvalidTokenError: authentication failed",
                "src/auth/secret_key.py:123",
                "TokenValidator.kt:42:9",
                "TokenValidator.java:42",
                "at com.example.TokenValidator.validate(TokenValidator.java:42)")) {
            assertEquals(line, TriageWorker.clean(line));
        }
        assertEquals("TokenExpiredException: [REDACTED]",
                TriageWorker.clean("TokenExpiredException: token: example"));
        assertEquals("TokenValidator.java:42 [REDACTED]",
                TriageWorker.clean("TokenValidator.java:42 pwd=example"));
        assertFalse(TriageWorker.clean("TokenExpiredException: secret_key: hunter2").contains("hunter2"));
        assertFalse(TriageWorker.clean("secret_key:123456").contains("123456"));
        assertFalse(TriageWorker.clean("secret_key.java: hunter2").contains("hunter2"));
        assertFalse(TriageWorker.clean("{\"TokenExpiredException\":\"hunter2\"}").contains("hunter2"));
        assertFalse(TriageWorker.clean("tokenValue=example").contains("example"));
        assertFalse(TriageWorker.clean("token_value: example").contains("example"));
        assertFalse(TriageWorker.clean("access_token: example").contains("example"));
        assertFalse(TriageWorker.clean("{\"tokenValue\":\"example\"}").contains("example"));
    }

    @Test
    void removesCredentialsAndBoundsLogLines() {
        assertEquals("failed [REDACTED]", TriageWorker.clean("failed password=hunter2"));
        assertFalse(TriageWorker.clean("Bearer 123456789").contains("123456789"));
        assertEquals("failed [REDACTED]", TriageWorker.clean("failed pwd=hunter2"));
        assertEquals("failed [REDACTED]", TriageWorker.clean("failed PWD : 'two words'"));
        assertEquals("status=ok", TriageWorker.clean("status=ok"));
        for (String key : List.of("pwd", "db_pwd", "private_key", "session.id", "api key", "passphrase")) {
            String line = "{\"details\":{\"" + key + "\": \"hunter2\"}}";
            assertFalse(TriageWorker.clean(line).contains("hunter2"), key);
        }
        assertEquals(1000, TriageWorker.clean("x".repeat(1500)).length());
        assertEquals("[REDACTED]", TriageWorker.clean("token".repeat(10_000) + "_custom: hunter2"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RG_TRIAGE_CHECK", matches = "true")
    void delayedTriageAndApproval(@org.junit.jupiter.api.io.TempDir java.nio.file.Path grants) throws Exception {
        String schema = "check_" + CryptoUtils.randomHex(8);
        var ds = new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:55439/postgres?currentSchema=" + schema,
                "postgres", "localcheck");
        Flyway.configure().dataSource(ds).schemas(schema).load().migrate();
        var db = JdbcClient.create(ds);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var project = db.sql("""
                WITH g AS (
                    INSERT INTO github_installations(installation_id, account_id, account_login, account_type, status)
                    VALUES (1, 1, 'test', 'USER', 'ACTIVE') RETURNING id
                )
                INSERT INTO projects(slug, name, api_key_prefix, api_key_hash, repo_full_name, alert_email,
                                     openobserve_stream, github_installation_id, github_repo_id)
                SELECT 'demo','demo','rg', repeat('a',64),'test/demo','dev@example.test','demo',id,1 FROM g
                RETURNING id
                """).query(UUID.class).single();
        var incidents = new IncidentJdbcRepository(db);
        var jobs = new TriageJdbcRepository(db);
        var trace = "a".repeat(32);
        var now = Instant.now();
        incidents.upsertOpenIncident(project, "dev", trace.repeat(2), "HIGH", trace, null, null,
                "error", null, null, null, "{}", now);
        assertTrue(jobs.claim().isEmpty());
        db.sql("UPDATE incidents SET triage_due_at = now() WHERE project_id = ?").param(project).update();
        incidents.upsertOpenIncident(project, "dev", trace.repeat(2), "HIGH", trace, null, null,
                "error", null, null, null, "{}", now.plusSeconds(5));
        var first = jobs.claim().orElseThrow();
        assertTrue(jobs.claim().isEmpty());
        jobs.retry(first);
        assertTrue(jobs.claim().isEmpty());
        db.sql("UPDATE incidents SET triage_due_at = now() WHERE project_id = ?").param(project).update();
        var job = jobs.claim().orElseThrow();
        assertFalse(jobs.saveLogs(first, "stale"));

        var logs = mock(OpenObserveClient.class);
        when(logs.searchByTraceId("demo", trace, job.occurred().minusSeconds(120),
                job.occurred().plusSeconds(5), 40)).thenReturn(List.of(
                        Map.of("body", "{\"pwd\":\"jsonValue\"}"), Map.of("message", "secret_key: hunter2"),
                        Map.of("body", "first pwd=plainValue")));
        var builder = mock(ChatClient.Builder.class, RETURNS_DEEP_STUBS);
        when(builder.build().prompt().system(anyString()).user(anyString()).call().entity(TriageWorker.Analysis.class))
                .thenReturn(new TriageWorker.Analysis("summary <b>test</b>", "cause", "File.java", 42));
        var app = mock(AppProperties.class);
        when(app.backendBaseUrl()).thenReturn("http://localhost:8080");
        var sender = spy(new JavaMailSenderImpl());
        sender.setHost("127.0.0.1");
        sender.setPort(11029);
        var sent = sender.createMimeMessage();
        doReturn(sent).when(sender).createMimeMessage();
        var templates = TemplateEngine.createPrecompiled(ContentType.Html);
        new TriageWorker(jobs, logs, builder, sender, tx, app, templates, "test@example.test", "localhost").process(job);
        String expectedLogs = "first [REDACTED]\n[REDACTED]\n{\"[REDACTED]";
        verify(builder.build().prompt().system(anyString())).user(endsWith("Logs:\n" + expectedLogs));
        assertEquals(expectedLogs, db.sql("SELECT recent_logs FROM incidents WHERE logs_fetched_at IS NOT NULL")
                .query(String.class).single());
        assertTrue(sent.isMimeType("text/html"));
        String html = (String) sent.getContent();
        assertTrue(html.contains("summary &lt;b&gt;test&lt;/b&gt;"));
        var links = java.util.regex.Pattern.compile("href=\"http://localhost:8080/api/v1/approvals/([\\w-]{43})\"")
                .matcher(html).results().map(match -> CryptoUtils.sha256Hex(match.group(1))).toList();
        assertEquals(2, links.size());
        var approvals = new ApprovalJdbcRepository(db);
        var publisher = new RunApprovalPublisher(db, grants);
        assertEquals("APPROVE", approvals.preview(links.getFirst(), null).action());
        publisher.publish();
        assertEquals(0, grants.toFile().list().length);
        assertEquals("DISMISS", approvals.preview(links.getLast(), null).action());
        db.sql("UPDATE github_installations SET account_type = 'ORGANIZATION'").update();
        UUID actor = db.sql("INSERT INTO users(github_user_id, github_login) VALUES (1, 'owner') RETURNING id")
                .query(UUID.class).single();
        db.sql("UPDATE projects SET created_by_user_id = ?").param(actor).update();
        assertThrows(AppException.NotFound.class, () -> approvals.preview(links.getFirst(), actor));
        db.sql("INSERT INTO user_github_installations(user_id, installation_id) SELECT ?, id FROM github_installations")
                .param(actor).update();
        assertThrows(AppException.NotFound.class, () -> approvals.preview(links.getFirst(), null));
        tx.executeWithoutResult(s -> {
            db.sql("UPDATE approval_tokens SET created_at = now() - interval '2 days', expires_at = now() - interval '1 day'").update();
            assertThrows(AppException.NotFound.class, () -> approvals.consume(links.getFirst(), actor));
            s.setRollbackOnly();
        });
        tx.executeWithoutResult(s -> {
            approvals.consume(links.getLast(), actor);
            publisher.publish();
            assertEquals(0, grants.toFile().list().length);
            assertEquals("DISMISSED", db.sql("SELECT status FROM incidents").query(String.class).single());
            s.setRollbackOnly();
        });
        tx.executeWithoutResult(s -> approvals.consume(links.getFirst(), actor));
        publisher.publish();
        publisher.publish();
        UUID run = db.sql("SELECT id FROM approval_tokens WHERE action = 'APPROVE'").query(UUID.class).single();
        assertEquals(1, grants.toFile().list().length);
        var grant = java.nio.file.Files.readAllLines(grants.resolve(run.toString()));
        assertEquals(List.of(run.toString(), job.id().toString(), project.toString()), grant.subList(0, 3));
        assertEquals(4, grant.size());
        assertThrows(AppException.NotFound.class, () -> approvals.consume(links.getFirst(), actor));
        assertThrows(AppException.NotFound.class, () -> approvals.consume(links.getLast(), actor));
        assertThrows(AppException.NotFound.class, () -> approvals.preview(links.getFirst(), null));
        assertThrows(AppException.NotFound.class, () -> approvals.preview(links.getLast(), null));
        assertEquals("APPROVED", db.sql("SELECT status FROM incidents").query(String.class).single());

        var service = new IncidentService(incidents);
        String id = job.id().toString();
        assertThrows(AppException.NotFound.class, () -> tx.executeWithoutResult(s ->
                service.deleteIncident(id, UUID.randomUUID())));
        tx.executeWithoutResult(s -> {
            db.sql("DELETE FROM user_github_installations WHERE user_id = ?").param(actor).update();
            assertThrows(AppException.NotFound.class, () -> service.deleteIncident(id, actor));
            s.setRollbackOnly();
        });
        db.sql("INSERT INTO fix_runs(incident_id, attempt_number, base_commit_sha) VALUES (?, 1, repeat('a',40))")
                .param(job.id()).update();
        assertThrows(AppException.Conflict.class, () -> tx.executeWithoutResult(s ->
                service.deleteIncident(id, actor)));
        db.sql("UPDATE fix_runs SET status = 'FAILED' WHERE incident_id = ?").param(job.id()).update();
        tx.executeWithoutResult(s -> service.deleteIncident(id, actor));
        assertEquals(0, db.sql("SELECT count(*) FROM incidents").query(Integer.class).single());
        assertEquals(0, db.sql("SELECT count(*) FROM approval_tokens").query(Integer.class).single());
        assertEquals(0, db.sql("SELECT count(*) FROM fix_runs").query(Integer.class).single());
        assertEquals(1, db.sql("SELECT count(*) FROM projects").query(Integer.class).single());
        assertThrows(AppException.NotFound.class, () -> tx.executeWithoutResult(s ->
                service.deleteIncident(id, actor)));
    }
}
