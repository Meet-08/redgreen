package com.meet.redgreen.features.fix;

import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.features.fix.FixJobs.PullNotice;
import gg.jte.ContentType;
import gg.jte.TemplateEngine;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessagePreparator;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PullRequestMailerTest {
    private final FixJobs jobs = mock(FixJobs.class);
    private final JavaMailSender mail = mock(JavaMailSender.class);
    private final PullNotice notice = new PullNotice(UUID.randomUUID(), UUID.randomUUID(),
            "team/orders", 42, "developer@example.test", 1);
    private PullRequestMailer worker;

    @BeforeEach void setup() {
        var app = mock(AppProperties.class);
        when(app.frontendUrl()).thenReturn("https://redgreen.example.test");
        worker = new PullRequestMailer(jobs, mail, TemplateEngine.createPrecompiled(ContentType.Html),
                app, "alerts@example.test", "smtp.example.test");
        when(jobs.recordDelivery(any(), anyBoolean())).thenReturn(true);
    }

    @Test void sendsBothFormatsToTheProjectDeveloper() throws Exception {
        var message = new JavaMailSenderImpl().createMimeMessage();
        doAnswer(call -> {
            call.getArgument(0, MimeMessagePreparator.class).prepare(message);
            message.saveChanges();
            return null;
        }).when(mail).send(any(MimeMessagePreparator.class));
        worker.deliver(notice);
        verify(jobs).recordDelivery(notice, true);
        assertEquals("alerts@example.test", message.getFrom()[0].toString());
        assertEquals(1, message.getAllRecipients().length);
        assertEquals(notice.email(), message.getAllRecipients()[0].toString());
        assertEquals("RedGreen review requested for team/orders #42", message.getSubject());
        var parts = new HashMap<String, String>();
        collect(message, parts);
        assertEquals(2, parts.size());
        for (String body : parts.values()) {
            assertTrue(body.contains("https://github.com/team/orders/pull/42"));
            assertTrue(body.contains("https://redgreen.example.test/incidents/" + notice.incident() + "#incident-fix"));
            assertFalse(body.contains("/approvals/"));
        }
        assertTrue(parts.get("html").contains(notice.run().toString()));
    }

    private static void collect(Part part, Map<String, String> parts) throws Exception {
        if (part.getContent() instanceof Multipart multi) {
            for (int i = 0; i < multi.getCount(); i++) collect(multi.getBodyPart(i), parts);
        } else {
            parts.put(part.isMimeType("text/html") ? "html" : "plain", part.getContent().toString());
        }
    }

    @Test @ExtendWith(OutputCaptureExtension.class)
    void retriesOnlyTheEmailAndOmitsSensitiveSmtpErrors(CapturedOutput output) {
        doThrow(new MailSendException("private server response " + notice.email()))
                .when(mail).send(any(MimeMessagePreparator.class));
        worker.deliver(notice);
        var last = new PullNotice(notice.run(), notice.incident(), notice.repo(), 42, notice.email(), 5);
        worker.deliver(last);
        verify(jobs).recordDelivery(notice, false);
        verify(jobs).recordDelivery(last, false);
        verifyNoMoreInteractions(jobs);
        assertTrue(output.getAll().contains("step=PR_EMAIL attempt=1 state=retry_pending"));
        assertTrue(output.getAll().contains("step=PR_EMAIL attempt=5 state=exhausted"));
        assertFalse(output.getAll().contains(notice.email()));
        assertFalse(output.getAll().contains("private server response"));
    }

    @Test void noPendingPublicationSendsNothing() {
        when(jobs.claimNotice()).thenReturn(Optional.empty());
        worker.poll();
        verify(jobs, timeout(2000)).claimNotice();
        verifyNoInteractions(mail);
    }

    @Test void rejectsInvalidPullDestination() {
        var bad = new PullNotice(notice.run(), notice.incident(), "team/../bad", 42, notice.email(), 1);
        worker.deliver(bad);
        verify(jobs).recordDelivery(bad, false);
        verifyNoInteractions(mail);
    }
}
