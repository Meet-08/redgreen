package com.meet.redgreen.features.triage;

import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.auth.SessionPrincipal;
import com.meet.redgreen.util.CryptoUtils;
import gg.jte.TemplateEngine;
import gg.jte.output.StringOutput;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.Map;

@lombok.extern.slf4j.Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/approvals")
class ApprovalController {
    private final ApprovalJdbcRepository approvals;
    private final TemplateEngine templates;

    @GetMapping("/{token}")
    ResponseEntity<String> confirm(@PathVariable String token, @AuthenticationPrincipal SessionPrincipal actor) {
        var decision = approvals.preview(hash(token), actor == null ? null : actor.userId());
        return page("pages/approval-confirm.jte", decision);
    }

    @PostMapping("/{token}")
    ResponseEntity<String> submit(@PathVariable String token, @AuthenticationPrincipal SessionPrincipal actor) {
        var decision = approvals.consume(hash(token), actor == null ? null : actor.userId());
        if ("APPROVE".equals(decision.action())) {
            log.info("run={} incident={} step=HUMAN_APPROVAL state=approved", decision.approvalId(), decision.incident());
        } else {
            log.info("incident={} step=HUMAN_APPROVAL state=dismissed", decision.incident());
        }
        return page("pages/approval-result.jte", decision);
    }

    private static String hash(String token) {
        if (!token.matches("[A-Za-z0-9_-]{43}")) throw new AppException.NotFound("Approval");
        return CryptoUtils.sha256Hex(token);
    }

    private ResponseEntity<String> page(String template, ApprovalJdbcRepository.Decision decision) {
        var html = new StringOutput();
        templates.render(template, Map.of(
                "approve", decision.action().equals("APPROVE"),
                "repo", decision.repo(),
                "incident", decision.incident().toString()
        ), html);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                .header("Referrer-Policy", "strict-origin")
                .header("Content-Security-Policy", "default-src 'none'; style-src 'self'; form-action 'self'; frame-ancestors 'none'")
                .body(html.toString());
    }
}
