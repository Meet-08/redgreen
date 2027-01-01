package com.meet.redgreen.features.fix;

import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.fix.FixJobs.PullNotice;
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
class PullRequestMailer {
    private final Semaphore slot = new Semaphore(1);
    private final FixJobs jobs;
    private final JavaMailSender mail;
    private final TemplateEngine templates;
    private final String base;
    private final String from;

    PullRequestMailer(FixJobs jobs, JavaMailSender mail, TemplateEngine templates, AppProperties properties,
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
                log.error("PR email queue error={}", ex.getClass().getSimpleName());
            } finally {
                slot.release();
            }
        });
    }

    void deliver(PullNotice notice) {
        log.info("run={} step=PR_EMAIL attempt={} state=started", notice.run(), notice.attempt());
        boolean sent = false;
        try {
            if (!notice.repo().matches("[A-Za-z0-9_-]+/[A-Za-z0-9_.-]+") || notice.repo().contains("..")
                    || notice.number() < 1) throw new AppException.BadRequest("Invalid pull request");
            String pull = "https://github.com/" + notice.repo() + "/pull/" + notice.number();
            String incident = base + "/incidents/" + notice.incident() + "#incident-fix";
            String title = notice.repo() + " #" + notice.number();
            var html = new StringOutput();
            templates.render("mail/pull-request.jte", Map.of("title", title, "pullUrl", pull,
                    "incidentUrl", incident, "run", notice.run().toString()), html);
            mail.send(mime -> {
                var message = new MimeMessageHelper(mime, true, "UTF-8");
                message.setFrom(from);
                message.setTo(notice.email());
                message.setSubject("RedGreen review requested for " + title);
                message.setText("The regression test and full suite passed. Review " + title + " on GitHub.\n"
                        + pull + "\n\nView the incident and verification results\n" + incident, html.toString());
            });
            sent = true;
        } catch (RuntimeException ex) {
            log.warn("run={} step=PR_EMAIL attempt={} state={} error={}", notice.run(), notice.attempt(),
                    notice.attempt() < FixJobs.MAX_EMAIL_ATTEMPTS ? "retry_pending" : "exhausted", ex.getClass().getSimpleName());
        }
        if (!jobs.recordDelivery(notice, sent)) {
            log.warn("run={} step=PR_EMAIL attempt={} state=stale", notice.run(), notice.attempt());
        } else if (sent) {
            log.info("run={} step=PR_EMAIL attempt={} state=sent", notice.run(), notice.attempt());
        }
    }
}
