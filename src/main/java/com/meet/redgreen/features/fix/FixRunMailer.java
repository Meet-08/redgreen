package com.meet.redgreen.features.fix;

import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.fix.FixJobs.RunNotice;
import gg.jte.TemplateEngine;
import gg.jte.output.StringOutput;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.Semaphore;

@Slf4j
@Component
@ConditionalOnProperty(name = "redgreen.worker.socket")
class FixRunMailer {
    private final Semaphore slot = new Semaphore(1);
    private final FixJobs jobs;
    private final JavaMailSender mail;
    private final TemplateEngine templates;
    private final String base;
    private final String from;

    FixRunMailer(FixJobs jobs, JavaMailSender mail, TemplateEngine templates, AppProperties properties,
                      @Value("${app.triage.from}") String from, @Value("${spring.mail.host}") String host) {
        AppException.require(host, "SMTP host");
        AppException.require(from, "SMTP sender");
        this.jobs = jobs;
        this.mail = mail;
        this.templates = templates;
        this.base = properties.frontendUrl();
        this.from = from;
    }

    @Scheduled(fixedDelay = 5000)
    void poll() {
        if (!slot.tryAcquire()) return;
        Thread.startVirtualThread(() -> {
            try {
                jobs.claimNotice().ifPresent(this::deliver);
            } catch (RuntimeException ex) {
                log.error("Fix run email queue error={}", ex.getClass().getSimpleName());
            } finally {
                slot.release();
            }
        });
    }

    void deliver(RunNotice notice) {
        String step = notice.opened() ? "PR_EMAIL" : "FAILURE_EMAIL";
        log.info("run={} step={} attempt={} state=started", notice.run(), step, notice.attempt());
        boolean sent = false;
        try {
            if (!notice.repo().matches("[A-Za-z0-9_-]+/[A-Za-z0-9_.-]+") || notice.repo().contains(".."))
                throw new AppException.BadRequest("Invalid repository");
            String incident = base + "/incidents/" + notice.incident() + "#incident-fix";
            var html = new StringOutput();
            String subject;
            String text;
            if (notice.opened()) {
                if (notice.number() == null || notice.number() < 1) throw new AppException.BadRequest("Invalid pull request");
                String pull = "https://github.com/" + notice.repo() + "/pull/" + notice.number();
                String title = notice.repo() + " #" + notice.number();
                templates.render("mail/pull-request.jte", Map.of("title", title, "pullUrl", pull,
                        "incidentUrl", incident, "run", notice.run().toString()), html);
                subject = "RedGreen review requested for " + title;
                text = "The regression test and full suite passed. Review " + title + " on GitHub.\n"
                        + pull + "\n\nView the incident and verification results\n" + incident;
            } else {
                String outcome = "TIMED_OUT".equals(notice.status()) ? "timed out" : "failed";
                subject = "RedGreen fix " + outcome + " for " + notice.repo();
                String reason = notice.failure().reason;
                templates.render("mail/fix-failure.jte", Map.of("title", subject, "step", notice.step(),
                        "reason", reason, "incidentUrl", incident, "run", notice.run().toString()), html);
                text = subject + "\n\nStep\n" + notice.step() + "\n\nReason\n" + reason
                        + "\n\nView incident\n" + incident + "\n\nRun " + notice.run();
            }
            mail.send(mime -> {
                var message = new MimeMessageHelper(mime, true, "UTF-8");
                message.setFrom(from);
                message.setTo(notice.email());
                message.setSubject(subject);
                message.setText(text, html.toString());
            });
            sent = true;
        } catch (RuntimeException ex) {
            log.warn("run={} step={} attempt={} state={} error={}", notice.run(), step, notice.attempt(),
                    notice.attempt() < FixJobs.MAX_EMAIL_ATTEMPTS ? "retry_pending" : "exhausted", ex.getClass().getSimpleName());
        }
        if (!jobs.recordDelivery(notice, sent)) {
            log.warn("run={} step={} attempt={} state=stale", notice.run(), step, notice.attempt());
        } else if (sent) {
            log.info("run={} step={} attempt={} state=sent", notice.run(), step, notice.attempt());
        }
    }
}
