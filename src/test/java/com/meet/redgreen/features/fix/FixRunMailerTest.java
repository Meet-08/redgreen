package com.meet.redgreen.features.fix;

import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.features.fix.FixJobs.RunNotice;
import gg.jte.ContentType;
import gg.jte.TemplateEngine;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

class FixRunMailerTest {
    private final FixJobs jobs = mock(FixJobs.class);
    private final JavaMailSender mail = mock(JavaMailSender.class);
    private final RunNotice notice = new RunNotice(UUID.randomUUID(), UUID.randomUUID(),
            "team/orders", 42, "developer@example.test", 1, "PR_OPENED", FixPhase.PUBLISH, null, null);
    private FixRunMailer worker;

    @BeforeEach void setup() {
        var app = mock(AppProperties.class);
        when(app.frontendUrl()).thenReturn("https://redgreen.example.test");
        worker = new FixRunMailer(jobs, mail, TemplateEngine.createPrecompiled(ContentType.Html),
                app, "alerts@example.test", "smtp.example.test");
        when(jobs.recordDelivery(any(), anyBoolean())).thenReturn(true);
    }

    private jakarta.mail.internet.MimeMessage captureMessage() {
        var message = new JavaMailSenderImpl().createMimeMessage();
        doAnswer(call -> {
            call.getArgument(0, MimeMessagePreparator.class).prepare(message);
            message.saveChanges();
            return null;
        }).when(mail).send(any(MimeMessagePreparator.class));
        return message;
    }

    @ParameterizedTest
    @CsvSource({
            "FAILED,SUITE,SUITE_FAILED,failed,Run the full test suite,full test suite did not pass",
            "FAILED,REPRODUCE,NOT_REPRODUCED,failed,Reproduce the expected failure,did not reproduce",
            "FAILED,SUITE,AUTHORIZATION,failed,Authorize publication,could not confirm",
            "TIMED_OUT,,DISPATCH_TIMEOUT,timed out,Dispatch to worker,within one hour",
            "TIMED_OUT,GREEN,EXPIRED,timed out,Generate a source patch,three hours",
            "TIMED_OUT,REGRESSION,TIMEOUT,timed out,Verify the frozen test,exceeded its time limit"
    })
    void failureIncludesSafeStepReasonAndLink(String status, FixPhase phase, FixFailure failure, String outcome,
                                              String step, String reason) throws Exception {
        var message = captureMessage();
        var failed = new RunNotice(notice.run(), notice.incident(), notice.repo(), null, notice.email(), 1,
                status, phase, 3, failure);
        worker.deliver(failed);
        verify(jobs).recordDelivery(failed, true);
        assertEquals(notice.email(), message.getAllRecipients()[0].toString());
        assertEquals("RedGreen fix " + outcome + " for team/orders", message.getSubject());
        var parts = new HashMap<String, String>();
        collect(message, parts);
        assertEquals(2, parts.size());
        for (var body : parts.values()) {
            assertTrue(body.contains(step));
            assertEquals(failure.step == null, body.contains("attempt 3"));
            assertTrue(body.contains(reason));
            assertTrue(body.contains("https://redgreen.example.test/incidents/" + notice.incident() + "#incident-fix"));
            assertTrue(body.contains(notice.run().toString()));
            assertFalse(body.contains("/pull/"));
            assertFalse(body.contains("/approvals/"));
        }
    }

    @Test void neverForwardsUnknownStoredErrors() {
        assertEquals(FixFailure.UNKNOWN, FixFailure.fromStored("private stack trace"));
        assertEquals(FixFailure.UNKNOWN, FixFailure.fromStored(null));
        assertEquals(FixFailure.EXPIRED, FixFailure.fromStored("EXPIRED"));
    }

    @Test void sendsBothFormatsToTheProjectDeveloper() throws Exception {
        var message = captureMessage();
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
        var last = new RunNotice(notice.run(), notice.incident(), notice.repo(), 42, notice.email(), 5, "PR_OPENED", FixPhase.PUBLISH, null, null);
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
        var bad = new RunNotice(notice.run(), notice.incident(), "team/../bad", 42, notice.email(), 1, "PR_OPENED", FixPhase.PUBLISH, null, null);
        worker.deliver(bad);
        verify(jobs).recordDelivery(bad, false);
        verifyNoInteractions(mail);
    }
}
