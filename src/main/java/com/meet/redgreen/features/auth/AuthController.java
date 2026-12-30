package com.meet.redgreen.features.auth;

import com.meet.redgreen.features.auth.AuthDtos.MeResponse;
import com.meet.redgreen.features.auth.AuthService.CallbackResult;
import com.meet.redgreen.features.auth.AuthService.LoginStart;
import com.meet.redgreen.util.CookieUtils;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    @GetMapping("/github/login")
    public ResponseEntity<Void> login(
            @RequestParam(name = "pending_install_id", required = false) String pendingInstallId
    ) {
        LoginStart start = authService.startLogin(pendingInstallId);
        return ResponseEntity.status(HttpStatus.FOUND)
                .header(HttpHeaders.SET_COOKIE, start.oauthContextCookie().toString())
                .location(URI.create(start.authorizeUrl()))
                .build();
    }

    @GetMapping("/github/callback")
    public ResponseEntity<Void> callback(
            @RequestParam(name = "code", required = false) String code,
            @RequestParam(name = "state", required = false) String state,
            @RequestParam(name = "error", required = false) String error,
            HttpServletRequest request
    ) {
        String rawOAuthCtx = CookieUtils.readCookie(request, CookieUtils.OAUTH_CTX_COOKIE).orElse(null);
        CallbackResult result = authService.handleCallback(code, state, error, rawOAuthCtx);

        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.FOUND)
                .header(HttpHeaders.SET_COOKIE, result.clearOAuthCookie().toString())
                .location(URI.create(result.redirectUrl()));
        if (result.sessionCookie() != null) {
            response.header(HttpHeaders.SET_COOKIE, result.sessionCookie().toString());
        }
        return response.build();
    }

    @GetMapping("/me")
    public MeResponse me(@AuthenticationPrincipal SessionPrincipal principal) {
        return authService.getMe(principal);
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@AuthenticationPrincipal SessionPrincipal principal) {
        ResponseCookie cleared = authService.logout(principal);
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, cleared.toString())
                .build();
    }
}
