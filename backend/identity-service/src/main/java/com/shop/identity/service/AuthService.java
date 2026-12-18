package com.shop.identity.service;

import com.shop.common.crypto.AesGcm;
import com.shop.common.security.JwtService;
import com.shop.common.web.ApiException;
import com.shop.identity.api.AuthDtos.*;
import com.shop.identity.config.AppProps;
import com.shop.identity.domain.Entities.*;
import com.shop.identity.domain.repo.*;
import com.shop.identity.security.TotpService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final SecureRandom RNG = new SecureRandom();
    private static final Set<String> MFA_ROLES = Set.of("SUPER_ADMIN", "ADMIN");
    private static final int MAX_OTP_ATTEMPTS = 5;

    private final UserRepository users;
    private final CredentialRepository credentials;
    private final MfaSettingsRepository mfaSettings;
    private final ChallengeRepository challenges;
    private final SessionRepository sessions;
    private final LoginAttemptRepository attempts;
    private final SecurityEventRepository events;
    private final StringRedisTemplate redis;
    private final JavaMailSender mail;
    private final PasswordEncoder encoder;
    private final JwtService jwt;
    private final AesGcm aes;
    private final TotpService totp;
    private final AppProps props;

    public AuthService(UserRepository users, CredentialRepository credentials, MfaSettingsRepository mfaSettings,
                       ChallengeRepository challenges, SessionRepository sessions, LoginAttemptRepository attempts,
                       SecurityEventRepository events, StringRedisTemplate redis, JavaMailSender mail,
                       PasswordEncoder encoder, JwtService jwt, AesGcm aes, TotpService totp, AppProps props) {
        this.users = users; this.credentials = credentials; this.mfaSettings = mfaSettings; this.challenges = challenges;
        this.sessions = sessions; this.attempts = attempts; this.events = events; this.redis = redis; this.mail = mail;
        this.encoder = encoder; this.jwt = jwt; this.aes = aes; this.totp = totp; this.props = props;
    }

    /** Result of a successful login: the response body plus the raw refresh token for the cookie. */
    public record Session2(AuthResponse body, String refreshToken) {}

    // ---------------------------------------------------------------- registration + OTP

    @Transactional
    public ChallengeResponse register(RegisterRequest r) {
        if (users.existsByEmailIgnoreCase(r.email())) throw ApiException.conflict("EMAIL_TAKEN", "Email already registered");
        if (users.existsByUsernameIgnoreCase(r.username())) throw ApiException.conflict("USERNAME_TAKEN", "Username already taken");
        if (r.phone() != null && !r.phone().isBlank() && users.existsByPhone(r.phone()))
            throw ApiException.conflict("PHONE_TAKEN", "Phone already registered");

        User u = new User(UUID.randomUUID());
        u.setUsername(r.username());
        u.setEmail(r.email().toLowerCase());
        u.setPhone(r.phone() == null || r.phone().isBlank() ? null : r.phone());
        u.setUserType(r.userType());
        u.setStatus("PENDING_VERIFICATION");
        users.save(u);
        credentials.save(new Credential(u.getId(), encoder.encode(r.password())));
        event(u.getId(), "ACCOUNT_REGISTERED", "INFO");
        return startOtp(u, "REGISTRATION");
    }

    private ChallengeResponse startOtp(User u, String purpose) {
        MfaChallenge c = challenges.save(new MfaChallenge(u.getId(), purpose, Instant.now().plus(Duration.ofMinutes(props.otpTtlMinutes()))));
        String otp = String.format("%06d", RNG.nextInt(1_000_000));
        try {
            // Only the hash is stored, and only in Redis with a TTL: never in a persistent table.
            redis.opsForValue().set("otp:" + c.getId(), AesGcm.sha256Hex(otp), Duration.ofMinutes(props.otpTtlMinutes()));
        } catch (DataAccessException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "OTP_STORE_DOWN", "Verification service unavailable, try again shortly");
        }
        SimpleMailMessage m = new SimpleMessageBuilder().to(u.getEmail()).from(props.mailFrom())
                .subject("Your verification code").text("Your verification code is " + otp + ". It expires in "
                        + props.otpTtlMinutes() + " minutes. If you did not request it, ignore this email.").build();
        try {
            mail.send(m);
        } catch (MailException e) {
            log.error("OTP email failed", e);
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "MAIL_DOWN", "Could not send verification email");
        }
        return new ChallengeResponse(c.getId(), props.otpTtlMinutes() * 60L);
    }

    @Transactional(noRollbackFor = ApiException.class)
    public void verifyOtp(VerifyOtpRequest r) {
        MfaChallenge c = consumeOtp(r.challengeId(), r.otp(), "REGISTRATION");
        User u = users.findById(c.getUserId()).orElseThrow();
        u.setStatus("ACTIVE");
        users.save(u);
        event(u.getId(), "ACCOUNT_VERIFIED", "INFO");
    }

    /** Validates a Redis-held OTP hash for a challenge; marks the challenge VERIFIED on success. */
    private MfaChallenge consumeOtp(UUID challengeId, String otp, String purpose) {
        MfaChallenge c = pendingChallenge(challengeId, purpose);
        c.setAttempts(c.getAttempts() + 1);
        String expected = redis.opsForValue().get("otp:" + c.getId());
        if (expected == null) { c.setStatus("EXPIRED"); challenges.save(c); throw ApiException.badRequest("OTP_EXPIRED", "Code expired, request a new one"); }
        if (!expected.equals(AesGcm.sha256Hex(otp))) {
            if (c.getAttempts() >= MAX_OTP_ATTEMPTS) { c.setStatus("FAILED"); redis.delete("otp:" + c.getId()); }
            challenges.save(c);
            throw ApiException.badRequest("OTP_INVALID", "Incorrect code");
        }
        c.setStatus("VERIFIED");
        challenges.save(c);
        redis.delete("otp:" + c.getId());
        return c;
    }

    // ---------------------------------------------------------------- password reset

    /** Always answers with a challenge id so the response never reveals whether the email is registered. */
    @Transactional
    public ChallengeResponse forgotPassword(String email) {
        User u = users.findByEmailIgnoreCaseAndDeletedAtIsNull(email.trim()).filter(x -> "ACTIVE".equals(x.getStatus())).orElse(null);
        if (u == null) return new ChallengeResponse(UUID.randomUUID(), props.otpTtlMinutes() * 60L);
        event(u.getId(), "PASSWORD_RESET_REQUESTED", "INFO");
        return startOtp(u, "PASSWORD_RESET");
    }

    @Transactional(noRollbackFor = ApiException.class)
    public void resetPassword(ResetPasswordRequest r) {
        MfaChallenge c = consumeOtp(r.challengeId(), r.otp(), "PASSWORD_RESET");
        Credential cred = credentials.findById(c.getUserId()).orElseThrow();
        cred.setPasswordHash(encoder.encode(r.newPassword()));
        credentials.save(cred);
        revokeAll(c.getUserId());
        User u = users.findById(c.getUserId()).orElseThrow();
        u.setFailedLoginCount(0);
        u.setLockedUntil(null);
        users.save(u);
        event(u.getId(), "PASSWORD_RESET_DONE", "WARNING");
    }

    // ---------------------------------------------------------------- session management

    @Transactional(readOnly = true)
    public List<SessionView> sessionsOf(UUID userId) {
        return sessions.findByUserIdAndRevokedAtIsNullAndExpiresAtAfter(userId, Instant.now()).stream()
                .map(s -> new SessionView(s.getId(), s.getCreatedAt(), s.getUpdatedAt(), s.getExpiresAt())).toList();
    }

    @Transactional
    public void revokeSession(UUID userId, UUID sessionId) {
        Session s = sessions.findById(sessionId).filter(x -> x.getUserId().equals(userId))
                .orElseThrow(() -> ApiException.notFound("SESSION_NOT_FOUND", "Session not found"));
        s.setRevokedAt(Instant.now());
        sessions.save(s);
    }

    @Transactional
    public void revokeAll(UUID userId) {
        sessions.findByUserIdAndRevokedAtIsNullAndExpiresAtAfter(userId, Instant.now()).forEach(s -> { s.setRevokedAt(Instant.now()); sessions.save(s); });
    }

    // ---------------------------------------------------------------- login + MFA

    @Transactional(noRollbackFor = ApiException.class)
    public Session2 login(LoginRequest r, String ip) {
        String id = r.identifier().trim();
        User u = (id.contains("@") ? users.findByEmailIgnoreCaseAndDeletedAtIsNull(id) : users.findByUsernameIgnoreCaseAndDeletedAtIsNull(id)).orElse(null);
        String emailHash = AesGcm.sha256Hex(id.toLowerCase());
        String ipHash = ip == null ? null : AesGcm.sha256Hex(ip);
        if (u == null) {
            attempts.save(new LoginAttempt(null, emailHash, ipHash, "UNKNOWN_USER"));
            throw ApiException.unauthorized("INVALID_CREDENTIALS", "Invalid credentials");
        }
        Instant now = Instant.now();
        if (u.getLockedUntil() != null && u.getLockedUntil().isAfter(now)) {
            attempts.save(new LoginAttempt(u.getId(), emailHash, ipHash, "LOCKED"));
            throw new ApiException(HttpStatus.LOCKED, "ACCOUNT_LOCKED", "Account temporarily locked, try again later");
        }
        Credential cred = credentials.findById(u.getId()).orElse(null);
        if (cred == null || !encoder.matches(r.password(), cred.getPasswordHash())) {
            u.setFailedLoginCount(u.getFailedLoginCount() + 1);
            if (u.getFailedLoginCount() >= props.loginMaxAttempts()) {
                u.setLockedUntil(now.plus(Duration.ofMinutes(props.lockMinutes())));
                u.setFailedLoginCount(0);
                event(u.getId(), "ACCOUNT_LOCKED", "WARNING");
            }
            users.save(u);
            attempts.save(new LoginAttempt(u.getId(), emailHash, ipHash, "BAD_PASSWORD"));
            throw ApiException.unauthorized("INVALID_CREDENTIALS", "Invalid credentials");
        }
        if ("PENDING_VERIFICATION".equals(u.getStatus())) throw ApiException.forbidden("ACCOUNT_NOT_VERIFIED", "Verify your email first");
        if (!"ACTIVE".equals(u.getStatus())) throw ApiException.forbidden("ACCOUNT_DISABLED", "Account is not active");

        u.setFailedLoginCount(0);
        u.setLockedUntil(null);
        users.save(u);
        attempts.save(new LoginAttempt(u.getId(), emailHash, ipHash, "SUCCESS"));

        if (MFA_ROLES.contains(u.getUserType())) {
            boolean enrolled = mfaSettings.findById(u.getId()).map(MfaSettings::isEnabled).orElse(false);
            if (!enrolled) throw ApiException.forbidden("MFA_NOT_CONFIGURED", "MFA is mandatory for this account and is not set up yet");
            MfaChallenge c = challenges.save(new MfaChallenge(u.getId(), "LOGIN", now.plus(Duration.ofMinutes(5))));
            return new Session2(new AuthResponse(true, c.getId(), null, null, null), null);
        }
        return issueSession(u, null);
    }

    @Transactional(noRollbackFor = ApiException.class)
    public Session2 verifyMfa(MfaVerifyRequest r) {
        MfaChallenge c = pendingChallenge(r.challengeId(), "LOGIN");
        if (c.getAttempts() >= MAX_OTP_ATTEMPTS) { c.setStatus("FAILED"); challenges.save(c); throw ApiException.tooMany("MFA_ATTEMPTS", "Too many attempts, sign in again"); }
        c.setAttempts(c.getAttempts() + 1);
        MfaSettings s = mfaSettings.findById(c.getUserId()).orElseThrow();
        long step = totp.verify(aes.decrypt(s.getSecretCiphertext()), r.code(), totp.currentStep());
        if (step < 0 || (s.getLastUsedStep() != null && step <= s.getLastUsedStep())) { // replay guard
            challenges.save(c);
            event(c.getUserId(), "MFA_FAILED", "WARNING");
            throw ApiException.unauthorized("MFA_INVALID", "Invalid authentication code");
        }
        s.setLastUsedStep(step);
        mfaSettings.save(s);
        c.setStatus("VERIFIED");
        challenges.save(c);
        return issueSession(users.findById(c.getUserId()).orElseThrow(), Instant.now());
    }

    // ---------------------------------------------------------------- sessions

    private Session2 issueSession(User u, Instant mfaAt) {
        String raw = randomToken();
        Instant now = Instant.now();
        sessions.save(new Session(u.getId(), AesGcm.sha256Hex(raw), mfaAt != null ? mfaAt : now, now.plus(Duration.ofDays(props.refreshTtlDays()))));
        return new Session2(authBody(u), raw);
    }

    private AuthResponse authBody(User u) {
        List<String> roles = List.of(u.getUserType());
        String token = jwt.issue(u.getId(), u.getUserType(), roles);
        return new AuthResponse(false, null, token, jwt.accessTtlSeconds(), view(u));
    }

    public UserView view(User u) {
        return new UserView(u.getId(), u.getUsername(), u.getEmail(), u.getUserType(), u.getStatus(), List.of(u.getUserType()));
    }

    /** Rotates the refresh token. Presenting an already-rotated token revokes the whole session (theft detection). */
    @Transactional(noRollbackFor = ApiException.class)
    public Session2 refresh(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) throw ApiException.unauthorized("NO_REFRESH_TOKEN", "Not signed in");
        String hash = AesGcm.sha256Hex(rawToken);
        Session s = sessions.findByRefreshTokenHash(hash).orElse(null);
        if (s == null) {
            sessions.findByPreviousTokenHash(hash).ifPresent(stolen -> {
                stolen.setRevokedAt(Instant.now());
                sessions.save(stolen);
                event(stolen.getUserId(), "REFRESH_TOKEN_REUSE", "CRITICAL");
            });
            throw ApiException.unauthorized("REFRESH_INVALID", "Session invalid, sign in again");
        }
        Instant now = Instant.now();
        if (s.getRevokedAt() != null || s.getExpiresAt().isBefore(now)) throw ApiException.unauthorized("REFRESH_EXPIRED", "Session expired, sign in again");
        User u = users.findById(s.getUserId()).orElseThrow();
        if (!"ACTIVE".equals(u.getStatus())) throw ApiException.unauthorized("ACCOUNT_DISABLED", "Account is not active");
        String next = randomToken();
        s.setPreviousTokenHash(hash);
        s.setRefreshTokenHash(AesGcm.sha256Hex(next));
        sessions.save(s);
        return new Session2(authBody(u), next);
    }

    @Transactional
    public void logout(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) return;
        sessions.findByRefreshTokenHash(AesGcm.sha256Hex(rawToken)).ifPresent(s -> { s.setRevokedAt(Instant.now()); sessions.save(s); });
    }

    @Transactional(readOnly = true)
    public UserView me(UUID userId) {
        return view(users.findById(userId).orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "User not found")));
    }

    // ---------------------------------------------------------------- helpers

    private MfaChallenge pendingChallenge(UUID id, String purpose) {
        MfaChallenge c = challenges.findById(id).orElseThrow(() -> ApiException.badRequest("CHALLENGE_NOT_FOUND", "Unknown or expired challenge"));
        if (!purpose.equals(c.getPurpose()) || !"PENDING".equals(c.getStatus()) || c.getExpiresAt().isBefore(Instant.now()))
            throw ApiException.badRequest("CHALLENGE_INVALID", "Challenge is no longer valid");
        return c;
    }

    private void event(UUID userId, String type, String severity) { events.save(new SecurityEvent(userId, type, severity)); }

    private static String randomToken() {
        byte[] b = new byte[32];
        RNG.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    /** Tiny fluent helper so the mail construction stays readable. */
    private static final class SimpleMessageBuilder {
        private final SimpleMailMessage m = new SimpleMailMessage();
        SimpleMessageBuilder to(String v) { m.setTo(v); return this; }
        SimpleMessageBuilder from(String v) { m.setFrom(v); return this; }
        SimpleMessageBuilder subject(String v) { m.setSubject(v); return this; }
        SimpleMessageBuilder text(String v) { m.setText(v); return this; }
        SimpleMailMessage build() { return m; }
    }
}

