package com.shop.identity.api;

import com.shop.common.crypto.AesGcm;
import com.shop.common.web.ApiException;
import com.shop.identity.domain.Entities.*;
import com.shop.identity.domain.repo.*;
import com.shop.identity.security.TotpService;
import com.shop.identity.service.AuthService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/** Service-to-service API used by admin-service (invitation flow). Not reachable through the Gateway; needs X-Internal-Key. */
@RestController
@RequestMapping("/api/internal/identity")
public class InternalIdentityController {

    public record CreateAdmin(@NotBlank @Size(min = 3, max = 100) @Pattern(regexp = "^[A-Za-z0-9_.-]+$") String username,
                              @NotBlank @Email String email, @Pattern(regexp = "^\\+?[0-9]{10,15}$") String phone) {}
    public record UserRef(UUID userId, boolean created) {}
    public record PasswordBody(@NotBlank @Size(min = 8, max = 72) @Pattern(regexp = "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d).+$", message = "needs upper, lower case and a digit") String password) {}
    public record MfaSetup(String secret, String otpauthUri) {}
    public record CodeBody(@NotBlank @Pattern(regexp = "^[0-9]{6}$") String code) {}
    public record StatusBody(@NotBlank @Pattern(regexp = "ACTIVE|SUSPENDED") String status) {}

    private final UserRepository users;
    private final CredentialRepository creds;
    private final MfaSettingsRepository mfa;
    private final SecurityEventRepository events;
    private final PasswordEncoder encoder;
    private final AesGcm aes;
    private final TotpService totp;
    private final AuthService auth;

    public InternalIdentityController(UserRepository users, CredentialRepository creds, MfaSettingsRepository mfa, SecurityEventRepository events,
                                      PasswordEncoder encoder, AesGcm aes, TotpService totp, AuthService auth) {
        this.users = users; this.creds = creds; this.mfa = mfa; this.events = events; this.encoder = encoder; this.aes = aes; this.totp = totp; this.auth = auth;
    }

    /** Idempotent: re-sending the same invitation returns the existing, still-uninvited ADMIN account. */
    @PostMapping("/admins")
    @Transactional
    public UserRef createAdmin(@Valid @RequestBody CreateAdmin r) {
        var existing = users.findByEmailIgnoreCaseAndDeletedAtIsNull(r.email());
        if (existing.isPresent()) {
            User u = existing.get();
            if ("ADMIN".equals(u.getUserType()) && u.getUsername().equalsIgnoreCase(r.username()) && !"ACTIVE".equals(u.getStatus())) return new UserRef(u.getId(), false);
            throw ApiException.conflict("EMAIL_TAKEN", "Email already registered");
        }
        if (users.existsByUsernameIgnoreCase(r.username())) throw ApiException.conflict("USERNAME_TAKEN", "Username already taken");
        if (r.phone() != null && !r.phone().isBlank() && users.existsByPhone(r.phone())) throw ApiException.conflict("PHONE_TAKEN", "Phone already registered");
        User u = new User(UUID.randomUUID());
        u.setUsername(r.username()); u.setEmail(r.email().toLowerCase()); u.setPhone(r.phone() == null || r.phone().isBlank() ? null : r.phone());
        u.setUserType("ADMIN"); u.setStatus("PENDING_VERIFICATION"); // becomes ACTIVE only after password + MFA are set
        users.save(u);
        events.save(new SecurityEvent(u.getId(), "ADMIN_ACCOUNT_CREATED", "INFO"));
        return new UserRef(u.getId(), true);
    }

    public record UserState(UUID userId, String userType, String status) {}

    /** Lets the authorization service refuse role assignments to missing or inactive accounts. No personal data. */
    @GetMapping("/users/{id}/state")
    public UserState userState(@org.springframework.web.bind.annotation.PathVariable UUID id) {
        User u = users.findById(id).filter(x -> x.getDeletedAt() == null).orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "User not found"));
        return new UserState(u.getId(), u.getUserType(), u.getStatus());
    }

    public record SecurityEventView(UUID id, UUID userId, String eventType, String severity, java.time.Instant createdAt) {}

    /** Feed for the audit service (it polls with the timestamp of the last event it stored). */
    @GetMapping("/security-events")
    public java.util.List<SecurityEventView> securityEvents(@RequestParam java.time.Instant since) {
        return events.findTop200ByCreatedAtAfterOrderByCreatedAtAsc(since).stream().map(e -> new SecurityEventView(e.getId(), e.getUserId(), e.getEventType(), e.getSeverity(), e.getCreatedAt())).toList();
    }

    public record UserInfo(UUID userId, String email, String username, String userType, String status) {}

    @GetMapping("/users/{id}")
    public UserInfo user(@PathVariable UUID id) {
        User u = users.findById(id).orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "User not found"));
        return new UserInfo(u.getId(), u.getEmail(), u.getUsername(), u.getUserType(), u.getStatus());
    }

    @PostMapping("/users/{id}/password")
    @Transactional
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setPassword(@PathVariable UUID id, @Valid @RequestBody PasswordBody b) {
        User u = users.findById(id).orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "User not found"));
        if ("ACTIVE".equals(u.getStatus())) throw ApiException.conflict("ALREADY_ACTIVE", "Account is already active");
        Credential c = creds.findById(id).orElse(new Credential(id, ""));
        c.setPasswordHash(encoder.encode(b.password()));
        creds.save(c);
    }

    /** Creates (or replaces, while still unconfirmed) the TOTP secret. */
    @PostMapping("/users/{id}/mfa/setup")
    @Transactional
    public MfaSetup mfaSetup(@PathVariable UUID id) {
        User u = users.findById(id).orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "User not found"));
        MfaSettings m = mfa.findById(id).orElse(new MfaSettings(id));
        if (m.isEnabled()) throw ApiException.conflict("MFA_ALREADY_ENABLED", "MFA is already enabled");
        String secret = totp.newSecret();
        m.setSecretCiphertext(aes.encrypt(secret));
        mfa.save(m);
        String uri = "otpauth://totp/MarketHub:" + u.getEmail() + "?secret=" + secret + "&issuer=MarketHub&digits=6&period=30";
        return new MfaSetup(secret, uri);
    }

    /** Verifies the first TOTP code, enables MFA and activates the account (password must already be set). */
    @PostMapping("/users/{id}/mfa/confirm")
    @Transactional(noRollbackFor = ApiException.class)
    public void mfaConfirm(@PathVariable UUID id, @Valid @RequestBody CodeBody b) {
        User u = users.findById(id).orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "User not found"));
        MfaSettings m = mfa.findById(id).orElseThrow(() -> ApiException.conflict("MFA_NOT_STARTED", "Start MFA setup first"));
        if (!creds.existsById(id)) throw ApiException.conflict("PASSWORD_NOT_SET", "Set a password first");
        long step = totp.verify(aes.decrypt(m.getSecretCiphertext()), b.code(), totp.currentStep());
        if (step < 0) throw ApiException.badRequest("MFA_INVALID", "Invalid authentication code");
        m.setEnabled(true); m.setLastUsedStep(step); mfa.save(m);
        u.setStatus("ACTIVE"); users.save(u);
        events.save(new SecurityEvent(id, "MFA_ENABLED", "INFO"));
    }

    @PostMapping("/users/{id}/status")
    @Transactional
    public void setStatus(@PathVariable UUID id, @Valid @RequestBody StatusBody b) {
        User u = users.findById(id).orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "User not found"));
        if ("SUPER_ADMIN".equals(u.getUserType())) throw ApiException.forbidden("SUPER_ADMIN_LOCKED", "A Super Admin account cannot be changed");
        if ("PENDING_VERIFICATION".equals(u.getStatus())) throw ApiException.conflict("NOT_ACTIVATED", "The account has not been activated yet");
        u.setStatus(b.status());
        if ("ACTIVE".equals(b.status())) { u.setLockedUntil(null); u.setFailedLoginCount(0); }
        users.save(u);
        if ("SUSPENDED".equals(b.status())) auth.revokeAll(id);
        events.save(new SecurityEvent(id, "ACCOUNT_" + b.status(), "WARNING"));
    }
}