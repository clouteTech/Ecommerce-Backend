package com.shop.identity.api;

import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.identity.api.AuthDtos.*;
import com.shop.identity.config.AppProps;
import com.shop.identity.service.AuthService;
import com.shop.identity.service.AuthService.Session2;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final String COOKIE = "refresh_token";
    private final AuthService auth;
    private final AppProps props;

    public AuthController(AuthService auth, AppProps props) { this.auth = auth; this.props = props; }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public ChallengeResponse register(@Valid @RequestBody RegisterRequest r) { return auth.register(r); }

    @PostMapping("/verify-otp")
    public ResponseEntity<Void> verifyOtp(@Valid @RequestBody VerifyOtpRequest r) { auth.verifyOtp(r); return ResponseEntity.noContent().build(); }

    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest r, HttpServletRequest req, HttpServletResponse res) {
        return respond(auth.login(r, req.getRemoteAddr()), res);
    }

    @PostMapping("/mfa/verify")
    public AuthResponse mfa(@Valid @RequestBody MfaVerifyRequest r, HttpServletResponse res) { return respond(auth.verifyMfa(r), res); }

    @PostMapping("/refresh")
    public AuthResponse refresh(HttpServletRequest req, HttpServletResponse res) {
        requireAjax(req);
        return respond(auth.refresh(cookie(req)), res);
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest req, HttpServletResponse res) {
        requireAjax(req);
        auth.logout(cookie(req));
        res.addHeader(HttpHeaders.SET_COOKIE, cookieFor("", Duration.ZERO).toString());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/forgot-password")
    public ChallengeResponse forgot(@Valid @RequestBody ForgotPasswordRequest r) { return auth.forgotPassword(r.email()); }

    @PostMapping("/reset-password")
    public ResponseEntity<Void> reset(@Valid @RequestBody ResetPasswordRequest r) { auth.resetPassword(r); return ResponseEntity.noContent().build(); }

    @GetMapping("/sessions")
    public java.util.List<SessionView> sessions(@AuthenticationPrincipal AuthUser user) { return auth.sessionsOf(user.userId()); }

    @DeleteMapping("/sessions/{id}")
    public ResponseEntity<Void> revoke(@AuthenticationPrincipal AuthUser user, @PathVariable java.util.UUID id) {
        auth.revokeSession(user.userId(), id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    public UserView me(@AuthenticationPrincipal AuthUser user) { return auth.me(user.userId()); }

    // The refresh token only ever travels in an HttpOnly cookie; it is never in a response body.
    private AuthResponse respond(Session2 s, HttpServletResponse res) {
        if (s.refreshToken() != null)
            res.addHeader(HttpHeaders.SET_COOKIE, cookieFor(s.refreshToken(), Duration.ofDays(props.refreshTtlDays())).toString());
        return s.body();
    }

    private ResponseCookie cookieFor(String value, Duration maxAge) {
        return ResponseCookie.from(COOKIE, value).httpOnly(true).secure(props.cookieSecure())
                .sameSite("Strict").path("/api/auth").maxAge(maxAge).build();
    }

    private static String cookie(HttpServletRequest req) {
        if (req.getCookies() == null) return null;
        for (var c : req.getCookies()) if (COOKIE.equals(c.getName())) return c.getValue();
        return null;
    }

    /** CSRF defence for cookie-authenticated endpoints: browsers cannot add this header cross-site without CORS approval. */
    private static void requireAjax(HttpServletRequest req) {
        if (!"XMLHttpRequest".equals(req.getHeader("X-Requested-With")))
            throw ApiException.forbidden("CSRF_CHECK_FAILED", "Missing X-Requested-With header");
    }
}
