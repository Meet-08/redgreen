package com.meet.redgreen.features.triage;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
class TriageStartup implements ApplicationRunner {
    private final ObjectProvider<TriageWorker> worker;

    @Override
    public void run(ApplicationArguments args) {
        if (worker.getIfAvailable() == null) {
            log.warn("Incident triage is disabled. Incidents will remain DETECTED. "
                    + "Use SPRING_PROFILES_ACTIVE=dev for Mailpit or TRIAGE_ENABLED=true with SMTP configured.");
        } else {
            log.info("Incident triage enabled. Polling for due incidents.");
        }
    }
}
