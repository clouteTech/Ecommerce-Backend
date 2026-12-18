package com.shop.identity.service;

import com.shop.common.crypto.AesGcm;
import com.shop.common.security.JwtService;
import com.shop.common.web.ApiException;
import com.shop.identity.api.AuthDtos.*;
import com.shop.identity.config.AppProps;
import com.shop.identity.domain.Entities.*;
import com.shop.identity.domain.repo.*;
import com.shop.identity.security.TotpService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AuthServiceTest {
    @Mock UserRepository users; @Mock CredentialRepository credentials; @Mock MfaSettingsRepository mfaSettings; @Mock ChallengeRepository challenges; @Mock SessionRepository sessions;
    @Mock LoginAttemptRepository attempts; @Mock SecurityEventRepository events; @Mock StringRedisTemplate redis; @Mock ValueOperations<String, String> valueOps; @Mock JavaMailSender mail; @Mock PasswordEncoder encoder;
    final JwtService jwt = new JwtService("identity-unit-secret-0123456789abcdef-xyz", 900);
    final AesGcm aes = new AesGcm("MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
    final TotpService totp = new TotpService();
    AppProps props = new AppProps("s", 900, 7, "k", false, 3, 15, 10, "no-reply@test", new AppProps.Seed("", ""), "http://x", "ik");
    AuthService svc;

    @BeforeEach void setUp() {
        svc = new AuthService(users, credentials, mfaSettings, challenges, sessions, attempts, events, redis, mail, encoder, jwt, aes, totp, props);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(challenges.save(any())).thenAnswer(i -> i.getArgument(0));
        when(encoder.encode(any())).thenAnswer(i -> "hash(" + i.getArgument(0) + ")");
    }

    private User user(String type, String status) { User u = new User(UUID.randomUUID()); u.setUsername("alice"); u.setEmail("alice@example.com"); u.setUserType(type); u.setStatus(status); return u; }
    private RegisterRequest reg(String phone) { return new RegisterRequest("alice", "Alice@Example.com", phone, "Passw0rdX", "CUSTOMER", "Alice A"); }
    private MfaChallenge challenge(UUID userId, String purpose) { return new MfaChallenge(userId, purpose, Instant.now().plusSeconds(300)); }

    // ---------- registration ----------
    @Test void registerStoresLowercaseEmailHashedPasswordAndSendsOtpMail() {
        ChallengeResponse r = svc.register(reg("9876543210"));
        ArgumentCaptor<User> uc = ArgumentCaptor.forClass(User.class); verify(users).save(uc.capture());
        assertThat(uc.getValue().getEmail()).isEqualTo("alice@example.com"); assertThat(uc.getValue().getStatus()).isEqualTo("PENDING_VERIFICATION"); assertThat(uc.getValue().getUserType()).isEqualTo("CUSTOMER");
        ArgumentCaptor<Credential> cc = ArgumentCaptor.forClass(Credential.class); verify(credentials).save(cc.capture());
        assertThat(cc.getValue().getPasswordHash()).isEqualTo("hash(Passw0rdX)").isNotEqualTo("Passw0rdX");
        ArgumentCaptor<SimpleMailMessage> mc = ArgumentCaptor.forClass(SimpleMailMessage.class); verify(mail).send(mc.capture());
        assertThat(mc.getValue().getTo()).containsExactly("alice@example.com"); assertThat(mc.getValue().getText()).containsPattern("\\d{6}");
        assertThat(r.expiresInSeconds()).isEqualTo(600);
    }
    @Test void registerStoresOnlyOtpHashInRedisWithTtl() {
        svc.register(reg(null));
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class), val = ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(key.capture(), val.capture(), eq(Duration.ofMinutes(10)));
        ArgumentCaptor<SimpleMailMessage> mc = ArgumentCaptor.forClass(SimpleMailMessage.class); verify(mail).send(mc.capture());
        String otp = mc.getValue().getText().replaceAll("\\D*(\\d{6}).*", "$1");
        assertThat(key.getValue()).startsWith("otp:"); assertThat(val.getValue()).hasSize(64).doesNotContain(otp).isEqualTo(AesGcm.sha256Hex(otp));
    }
    @Test void registerBlankPhoneIsStoredAsNullAndNotCheckedForDuplicates() {
        svc.register(reg("  "));
        ArgumentCaptor<User> uc = ArgumentCaptor.forClass(User.class); verify(users).save(uc.capture());
        assertThat(uc.getValue().getPhone()).isNull(); verify(users, never()).existsByPhone(any());
    }
    @Test void registerRejectsDuplicateEmailUsernameAndPhone() {
        when(users.existsByEmailIgnoreCase("Alice@Example.com")).thenReturn(true);
        assertThatThrownBy(() -> svc.register(reg(null))).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("EMAIL_TAKEN"));
        when(users.existsByEmailIgnoreCase(any())).thenReturn(false); when(users.existsByUsernameIgnoreCase("alice")).thenReturn(true);
        assertThatThrownBy(() -> svc.register(reg(null))).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("USERNAME_TAKEN"));
        when(users.existsByUsernameIgnoreCase(any())).thenReturn(false); when(users.existsByPhone("9876543210")).thenReturn(true);
        assertThatThrownBy(() -> svc.register(reg("9876543210"))).isInstanceOfSatisfying(ApiException.class, e -> { assertThat(e.code()).isEqualTo("PHONE_TAKEN"); assertThat(e.status().value()).isEqualTo(409); });
        verify(users, never()).save(any());
    }
    @Test void registerFailsWith503WhenRedisIsDown() {
        doThrow(new org.springframework.data.redis.RedisConnectionFailureException("down")).when(valueOps).set(anyString(), anyString(), any(Duration.class));
        assertThatThrownBy(() -> svc.register(reg(null))).isInstanceOfSatisfying(ApiException.class, e -> { assertThat(e.status().value()).isEqualTo(503); assertThat(e.code()).isEqualTo("OTP_STORE_DOWN"); });
        verify(mail, never()).send(any(SimpleMailMessage.class));
    }
    @Test void registerFailsWith503WhenMailIsDown() {
        doThrow(new MailSendException("smtp down")).when(mail).send(any(SimpleMailMessage.class));
        assertThatThrownBy(() -> svc.register(reg(null))).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("MAIL_DOWN"));
    }

    // ---------- OTP verification ----------
    @Test void verifyOtpActivatesAccountAndConsumesOtp() {
        User u = user("CUSTOMER", "PENDING_VERIFICATION"); MfaChallenge c = challenge(u.getId(), "REGISTRATION");
        when(challenges.findById(c.getId())).thenReturn(Optional.of(c)); when(valueOps.get("otp:" + c.getId())).thenReturn(AesGcm.sha256Hex("123456")); when(users.findById(u.getId())).thenReturn(Optional.of(u));
        svc.verifyOtp(new VerifyOtpRequest(c.getId(), "123456"));
        assertThat(u.getStatus()).isEqualTo("ACTIVE"); assertThat(c.getStatus()).isEqualTo("VERIFIED"); verify(redis).delete("otp:" + c.getId());
    }
    @Test void verifyOtpWrongCodeIsRejectedAndCountsAttempt() {
        MfaChallenge c = challenge(UUID.randomUUID(), "REGISTRATION");
        when(challenges.findById(c.getId())).thenReturn(Optional.of(c)); when(valueOps.get(anyString())).thenReturn(AesGcm.sha256Hex("123456"));
        assertThatThrownBy(() -> svc.verifyOtp(new VerifyOtpRequest(c.getId(), "000000"))).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("OTP_INVALID"));
        assertThat(c.getAttempts()).isEqualTo(1); assertThat(c.getStatus()).isEqualTo("PENDING"); verify(users, never()).save(any());
    }
    @Test void verifyOtpFifthWrongAttemptBurnsTheChallenge() {
        MfaChallenge c = challenge(UUID.randomUUID(), "REGISTRATION"); c.setAttempts(4);
        when(challenges.findById(c.getId())).thenReturn(Optional.of(c)); when(valueOps.get(anyString())).thenReturn(AesGcm.sha256Hex("123456"));
        assertThatThrownBy(() -> svc.verifyOtp(new VerifyOtpRequest(c.getId(), "000000"))).isInstanceOf(ApiException.class);
        assertThat(c.getStatus()).isEqualTo("FAILED"); verify(redis).delete("otp:" + c.getId());
    }
    @Test void verifyOtpExpiredInRedisMarksChallengeExpired() {
        MfaChallenge c = challenge(UUID.randomUUID(), "REGISTRATION");
        when(challenges.findById(c.getId())).thenReturn(Optional.of(c)); when(valueOps.get(anyString())).thenReturn(null);
        assertThatThrownBy(() -> svc.verifyOtp(new VerifyOtpRequest(c.getId(), "123456"))).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("OTP_EXPIRED"));
        assertThat(c.getStatus()).isEqualTo("EXPIRED");
    }
    @Test void verifyOtpUnknownWrongPurposeUsedOrPastDueChallengesAreRejected() {
        UUID unknown = UUID.randomUUID(); when(challenges.findById(unknown)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> svc.verifyOtp(new VerifyOtpRequest(unknown, "123456"))).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("CHALLENGE_NOT_FOUND"));
        MfaChallenge wrongPurpose = challenge(UUID.randomUUID(), "PASSWORD_RESET"), used = challenge(UUID.randomUUID(), "REGISTRATION"), late = new MfaChallenge(UUID.randomUUID(), "REGISTRATION", Instant.now().minusSeconds(1));
        used.setStatus("VERIFIED");
        for (MfaChallenge c : List.of(wrongPurpose, used, late)) {
            when(challenges.findById(c.getId())).thenReturn(Optional.of(c));
            assertThatThrownBy(() -> svc.verifyOtp(new VerifyOtpRequest(c.getId(), "123456"))).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("CHALLENGE_INVALID"));
        }
    }

    // ---------- password reset ----------
    @Test void forgotPasswordForUnknownEmailLooksIdenticalAndSendsNothing() {
        when(users.findByEmailIgnoreCaseAndDeletedAtIsNull("ghost@x.com")).thenReturn(Optional.empty());
        ChallengeResponse r = svc.forgotPassword(" ghost@x.com ");
        assertThat(r.challengeId()).isNotNull(); assertThat(r.expiresInSeconds()).isEqualTo(600); verifyNoInteractions(mail, challenges);
    }
    @Test void forgotPasswordForInactiveAccountIsTreatedLikeUnknown() {
        User u = user("CUSTOMER", "SUSPENDED"); when(users.findByEmailIgnoreCaseAndDeletedAtIsNull(any())).thenReturn(Optional.of(u));
        svc.forgotPassword("alice@example.com"); verifyNoInteractions(mail);
    }
    @Test void forgotPasswordForActiveAccountSendsOtp() {
        User u = user("CUSTOMER", "ACTIVE"); when(users.findByEmailIgnoreCaseAndDeletedAtIsNull(any())).thenReturn(Optional.of(u));
        svc.forgotPassword("alice@example.com"); verify(mail).send(any(SimpleMailMessage.class)); verify(events).save(argThat(e -> "PASSWORD_RESET_REQUESTED".equals(e.getEventType())));
    }
    @Test void resetPasswordChangesHashRevokesAllSessionsAndUnlocksAccount() {
        User u = user("CUSTOMER", "ACTIVE"); u.setFailedLoginCount(2); u.setLockedUntil(Instant.now().plusSeconds(600));
        MfaChallenge c = challenge(u.getId(), "PASSWORD_RESET"); Credential cred = new Credential(u.getId(), "old");
        Session s = new Session(u.getId(), "h", Instant.now(), Instant.now().plusSeconds(100));
        when(challenges.findById(c.getId())).thenReturn(Optional.of(c)); when(valueOps.get(anyString())).thenReturn(AesGcm.sha256Hex("654321"));
        when(credentials.findById(u.getId())).thenReturn(Optional.of(cred)); when(users.findById(u.getId())).thenReturn(Optional.of(u));
        when(sessions.findByUserIdAndRevokedAtIsNullAndExpiresAtAfter(eq(u.getId()), any())).thenReturn(List.of(s));
        svc.resetPassword(new ResetPasswordRequest(c.getId(), "654321", "NewPassw0rd"));
        assertThat(cred.getPasswordHash()).isEqualTo("hash(NewPassw0rd)"); assertThat(s.getRevokedAt()).isNotNull(); assertThat(u.getFailedLoginCount()).isZero(); assertThat(u.getLockedUntil()).isNull();
        verify(events).save(argThat(e -> "PASSWORD_RESET_DONE".equals(e.getEventType()) && "WARNING".equals(e.getSeverity())));
    }
    @Test void resetPasswordWithWrongOtpChangesNothing() {
        MfaChallenge c = challenge(UUID.randomUUID(), "PASSWORD_RESET");
        when(challenges.findById(c.getId())).thenReturn(Optional.of(c)); when(valueOps.get(anyString())).thenReturn(AesGcm.sha256Hex("654321"));
        assertThatThrownBy(() -> svc.resetPassword(new ResetPasswordRequest(c.getId(), "111111", "NewPassw0rd"))).isInstanceOf(ApiException.class);
        verifyNoInteractions(credentials);
    }

    // ---------- login ----------
    private LoginRequest login(String id) { return new LoginRequest(id, "Passw0rdX"); }
    private void withUser(User u, boolean passwordOk) {
        when(users.findByUsernameIgnoreCaseAndDeletedAtIsNull(u.getUsername())).thenReturn(Optional.of(u)); when(users.findByEmailIgnoreCaseAndDeletedAtIsNull(u.getEmail())).thenReturn(Optional.of(u));
        when(credentials.findById(u.getId())).thenReturn(Optional.of(new Credential(u.getId(), "stored")));
        when(encoder.matches(any(), eq("stored"))).thenReturn(passwordOk);
    }
    @Test void loginUnknownUserIsGenericInvalidCredentialsAndRecordsHashedAttempt() {
        when(users.findByUsernameIgnoreCaseAndDeletedAtIsNull("ghost")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> svc.login(login("ghost"), "10.0.0.1")).isInstanceOfSatisfying(ApiException.class, e -> { assertThat(e.status().value()).isEqualTo(401); assertThat(e.code()).isEqualTo("INVALID_CREDENTIALS"); });
        ArgumentCaptor<LoginAttempt> a = ArgumentCaptor.forClass(LoginAttempt.class); verify(attempts).save(a.capture());
        assertThat(a.getValue().getOutcome()).isEqualTo("UNKNOWN_USER"); assertThat(a.getValue().getIpHash()).isEqualTo(AesGcm.sha256Hex("10.0.0.1")).doesNotContain("10.0.0.1"); assertThat(a.getValue().getEmailHash()).isEqualTo(AesGcm.sha256Hex("ghost"));
    }
    @Test void loginWithEmailIdentifierLooksUpByEmail() {
        User u = user("CUSTOMER", "ACTIVE"); withUser(u, true);
        svc.login(login("alice@example.com"), "1.1.1.1");
        verify(users).findByEmailIgnoreCaseAndDeletedAtIsNull("alice@example.com"); verify(users, never()).findByUsernameIgnoreCaseAndDeletedAtIsNull(any());
    }
    @Test void wrongPasswordIncrementsFailureCounterAndGivesGenericError() {
        User u = user("CUSTOMER", "ACTIVE"); withUser(u, false);
        assertThatThrownBy(() -> svc.login(login("alice"), "1.1.1.1")).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("INVALID_CREDENTIALS"));
        assertThat(u.getFailedLoginCount()).isEqualTo(1); assertThat(u.getLockedUntil()).isNull(); verify(attempts).save(argThat(a -> "BAD_PASSWORD".equals(a.getOutcome())));
    }
    @Test void reachingMaxFailedAttemptsLocksTheAccountAndResetsCounter() {
        User u = user("CUSTOMER", "ACTIVE"); u.setFailedLoginCount(2); withUser(u, false);
        assertThatThrownBy(() -> svc.login(login("alice"), "1.1.1.1")).isInstanceOf(ApiException.class);
        assertThat(u.getLockedUntil()).isAfter(Instant.now().plus(Duration.ofMinutes(14))); assertThat(u.getFailedLoginCount()).isZero();
        verify(events).save(argThat(e -> "ACCOUNT_LOCKED".equals(e.getEventType())));
    }
    @Test void lockedAccountIsRejectedWith423EvenWithCorrectPassword() {
        User u = user("CUSTOMER", "ACTIVE"); u.setLockedUntil(Instant.now().plusSeconds(300)); withUser(u, true);
        assertThatThrownBy(() -> svc.login(login("alice"), "1.1.1.1")).isInstanceOfSatisfying(ApiException.class, e -> { assertThat(e.status().value()).isEqualTo(423); assertThat(e.code()).isEqualTo("ACCOUNT_LOCKED"); });
        verifyNoInteractions(sessions); verify(encoder, never()).matches(any(), any());
    }
    @Test void expiredLockDoesNotBlockLogin() {
        User u = user("CUSTOMER", "ACTIVE"); u.setLockedUntil(Instant.now().minusSeconds(1)); withUser(u, true);
        assertThat(svc.login(login("alice"), "1.1.1.1").body().accessToken()).isNotBlank(); assertThat(u.getLockedUntil()).isNull();
    }
    @Test void unverifiedAndDisabledAccountsCannotLogIn() {
        User pending = user("CUSTOMER", "PENDING_VERIFICATION"); withUser(pending, true);
        assertThatThrownBy(() -> svc.login(login("alice"), "1.1.1.1")).isInstanceOfSatisfying(ApiException.class, e -> { assertThat(e.status().value()).isEqualTo(403); assertThat(e.code()).isEqualTo("ACCOUNT_NOT_VERIFIED"); });
        User blocked = user("CUSTOMER", "SUSPENDED"); withUser(blocked, true);
        assertThatThrownBy(() -> svc.login(login("alice"), "1.1.1.1")).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("ACCOUNT_DISABLED"));
    }
    @Test void missingCredentialRowIsTreatedAsBadPassword() {
        User u = user("CUSTOMER", "ACTIVE"); when(users.findByUsernameIgnoreCaseAndDeletedAtIsNull("alice")).thenReturn(Optional.of(u)); when(credentials.findById(u.getId())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> svc.login(login("alice"), "1.1.1.1")).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("INVALID_CREDENTIALS"));
    }
    @Test void successfulCustomerLoginIssuesVerifiableAccessTokenAndHashedRefreshSession() {
        User u = user("CUSTOMER", "ACTIVE"); u.setFailedLoginCount(2); withUser(u, true);
        AuthService.Session2 s = svc.login(login("alice"), null);
        assertThat(u.getFailedLoginCount()).isZero(); assertThat(s.body().mfaRequired()).isFalse(); assertThat(s.body().expiresIn()).isEqualTo(900L);
        var parsed = jwt.parse(s.body().accessToken()); assertThat(parsed.userId()).isEqualTo(u.getId()); assertThat(parsed.roles()).containsExactly("CUSTOMER");
        ArgumentCaptor<Session> sc = ArgumentCaptor.forClass(Session.class); verify(sessions).save(sc.capture());
        assertThat(sc.getValue().getRefreshTokenHash()).isEqualTo(AesGcm.sha256Hex(s.refreshToken())).isNotEqualTo(s.refreshToken());
        assertThat(sc.getValue().getExpiresAt()).isAfter(Instant.now().plus(Duration.ofDays(6)));
        verify(attempts).save(argThat(a -> "SUCCESS".equals(a.getOutcome())));
    }
    @Test void adminWithoutMfaEnrollmentIsRefused() {
        User u = user("ADMIN", "ACTIVE"); withUser(u, true); when(mfaSettings.findById(u.getId())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> svc.login(login("alice"), "1.1.1.1")).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("MFA_NOT_CONFIGURED"));
        verifyNoInteractions(sessions);
    }
    @Test void adminWithMfaGetsChallengeInsteadOfSession() {
        for (String type : List.of("ADMIN", "SUPER_ADMIN")) {
            User u = user(type, "ACTIVE"); withUser(u, true); MfaSettings m = new MfaSettings(u.getId()); m.setEnabled(true); when(mfaSettings.findById(u.getId())).thenReturn(Optional.of(m));
            AuthService.Session2 s = svc.login(login("alice"), "1.1.1.1");
            assertThat(s.body().mfaRequired()).isTrue(); assertThat(s.body().challengeId()).isNotNull(); assertThat(s.body().accessToken()).isNull(); assertThat(s.refreshToken()).isNull();
        }
        verifyNoInteractions(sessions);
    }
    @Test void adminWithDisabledMfaSettingIsRefused() {
        User u = user("ADMIN", "ACTIVE"); withUser(u, true); MfaSettings m = new MfaSettings(u.getId()); m.setEnabled(false); when(mfaSettings.findById(u.getId())).thenReturn(Optional.of(m));
        assertThatThrownBy(() -> svc.login(login("alice"), "1.1.1.1")).isInstanceOf(ApiException.class);
    }

    // ---------- MFA verify ----------
    private record MfaFixture(User user, MfaChallenge challenge, MfaSettings settings, String secret) {}
    private MfaFixture mfa() {
        User u = user("ADMIN", "ACTIVE"); String secret = totp.newSecret(); MfaSettings m = new MfaSettings(u.getId()); m.setEnabled(true); m.setSecretCiphertext(aes.encrypt(secret));
        MfaChallenge c = challenge(u.getId(), "LOGIN");
        when(challenges.findById(c.getId())).thenReturn(Optional.of(c)); when(mfaSettings.findById(u.getId())).thenReturn(Optional.of(m)); when(users.findById(u.getId())).thenReturn(Optional.of(u));
        return new MfaFixture(u, c, m, secret);
    }
    @Test void verifyMfaWithValidCodeIssuesSessionAndRecordsStep() {
        MfaFixture f = mfa();
        AuthService.Session2 s = svc.verifyMfa(new MfaVerifyRequest(f.challenge().getId(), totp.codeAt(f.secret(), totp.currentStep())));
        assertThat(s.body().accessToken()).isNotBlank(); assertThat(f.challenge().getStatus()).isEqualTo("VERIFIED"); assertThat(f.settings().getLastUsedStep()).isNotNull();
        ArgumentCaptor<Session> sc = ArgumentCaptor.forClass(Session.class); verify(sessions).save(sc.capture()); assertThat(sc.getValue().getMfaVerifiedAt()).isNotNull();
    }
    @Test void verifyMfaRejectsWrongCodeAndLogsEvent() {
        MfaFixture f = mfa();
        assertThatThrownBy(() -> svc.verifyMfa(new MfaVerifyRequest(f.challenge().getId(), "000000"))).isInstanceOfSatisfying(ApiException.class, e -> { assertThat(e.status().value()).isEqualTo(401); assertThat(e.code()).isEqualTo("MFA_INVALID"); });
        verify(events).save(argThat(e -> "MFA_FAILED".equals(e.getEventType()))); verifyNoInteractions(sessions);
    }
    @Test void verifyMfaRejectsReplayOfAnAlreadyUsedCode() {
        MfaFixture f = mfa(); long step = totp.currentStep(); f.settings().setLastUsedStep(step);
        assertThatThrownBy(() -> svc.verifyMfa(new MfaVerifyRequest(f.challenge().getId(), totp.codeAt(f.secret(), step)))).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("MFA_INVALID"));
        verifyNoInteractions(sessions);
    }
    @Test void verifyMfaLocksOutAfterTooManyAttempts() {
        MfaFixture f = mfa(); f.challenge().setAttempts(5);
        assertThatThrownBy(() -> svc.verifyMfa(new MfaVerifyRequest(f.challenge().getId(), "123456"))).isInstanceOfSatisfying(ApiException.class, e -> { assertThat(e.status().value()).isEqualTo(429); assertThat(e.code()).isEqualTo("MFA_ATTEMPTS"); });
        assertThat(f.challenge().getStatus()).isEqualTo("FAILED");
    }
    @Test void verifyMfaRejectsChallengeOfAnotherPurpose() {
        MfaChallenge reg = challenge(UUID.randomUUID(), "REGISTRATION"); when(challenges.findById(reg.getId())).thenReturn(Optional.of(reg));
        assertThatThrownBy(() -> svc.verifyMfa(new MfaVerifyRequest(reg.getId(), "123456"))).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("CHALLENGE_INVALID"));
    }

    // ---------- refresh / logout / sessions ----------
    @Test void refreshWithoutTokenIsUnauthorized() {
        for (String t : new String[]{null, "", "  "}) assertThatThrownBy(() -> svc.refresh(t)).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("NO_REFRESH_TOKEN"));
    }
    @Test void refreshRotatesTokenAndKeepsOldHashForTheftDetection() {
        User u = user("CUSTOMER", "ACTIVE"); Session s = new Session(u.getId(), AesGcm.sha256Hex("old"), Instant.now(), Instant.now().plusSeconds(1000));
        when(sessions.findByRefreshTokenHash(AesGcm.sha256Hex("old"))).thenReturn(Optional.of(s)); when(users.findById(u.getId())).thenReturn(Optional.of(u));
        AuthService.Session2 r = svc.refresh("old");
        assertThat(r.refreshToken()).isNotEqualTo("old"); assertThat(s.getPreviousTokenHash()).isEqualTo(AesGcm.sha256Hex("old")); assertThat(s.getRefreshTokenHash()).isEqualTo(AesGcm.sha256Hex(r.refreshToken())); assertThat(r.body().accessToken()).isNotBlank();
    }
    @Test void reusingARotatedRefreshTokenRevokesTheSessionAndRaisesCriticalEvent() {
        Session stolen = new Session(UUID.randomUUID(), "current", Instant.now(), Instant.now().plusSeconds(1000));
        when(sessions.findByRefreshTokenHash(any())).thenReturn(Optional.empty()); when(sessions.findByPreviousTokenHash(AesGcm.sha256Hex("rotated"))).thenReturn(Optional.of(stolen));
        assertThatThrownBy(() -> svc.refresh("rotated")).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("REFRESH_INVALID"));
        assertThat(stolen.getRevokedAt()).isNotNull(); verify(events).save(argThat(e -> "REFRESH_TOKEN_REUSE".equals(e.getEventType()) && "CRITICAL".equals(e.getSeverity())));
    }
    @Test void unknownRefreshTokenIsRejectedWithoutSideEffects() {
        when(sessions.findByRefreshTokenHash(any())).thenReturn(Optional.empty()); when(sessions.findByPreviousTokenHash(any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> svc.refresh("nope")).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("REFRESH_INVALID")); verifyNoInteractions(events);
    }
    @Test void revokedOrExpiredRefreshSessionIsRejected() {
        Session revoked = new Session(UUID.randomUUID(), AesGcm.sha256Hex("a"), Instant.now(), Instant.now().plusSeconds(1000)); revoked.setRevokedAt(Instant.now());
        Session expired = new Session(UUID.randomUUID(), AesGcm.sha256Hex("b"), Instant.now(), Instant.now().minusSeconds(1));
        when(sessions.findByRefreshTokenHash(AesGcm.sha256Hex("a"))).thenReturn(Optional.of(revoked)); when(sessions.findByRefreshTokenHash(AesGcm.sha256Hex("b"))).thenReturn(Optional.of(expired));
        for (String t : List.of("a", "b")) assertThatThrownBy(() -> svc.refresh(t)).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("REFRESH_EXPIRED"));
    }
    @Test void refreshForSuspendedUserIsRejected() {
        User u = user("CUSTOMER", "SUSPENDED"); Session s = new Session(u.getId(), AesGcm.sha256Hex("t"), Instant.now(), Instant.now().plusSeconds(1000));
        when(sessions.findByRefreshTokenHash(AesGcm.sha256Hex("t"))).thenReturn(Optional.of(s)); when(users.findById(u.getId())).thenReturn(Optional.of(u));
        assertThatThrownBy(() -> svc.refresh("t")).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("ACCOUNT_DISABLED"));
    }
    @Test void logoutRevokesMatchingSessionAndIgnoresBlankOrUnknownTokens() {
        Session s = new Session(UUID.randomUUID(), AesGcm.sha256Hex("t"), Instant.now(), Instant.now().plusSeconds(1000));
        when(sessions.findByRefreshTokenHash(AesGcm.sha256Hex("t"))).thenReturn(Optional.of(s));
        svc.logout("t"); assertThat(s.getRevokedAt()).isNotNull();
        svc.logout(null); svc.logout(" "); svc.logout("unknown");
        verify(sessions, times(1)).save(any());
    }
    @Test void revokeSessionOnlyWorksForTheOwner() {
        UUID owner = UUID.randomUUID(); Session s = new Session(owner, "h", Instant.now(), Instant.now().plusSeconds(100)); when(sessions.findById(s.getId())).thenReturn(Optional.of(s));
        assertThatThrownBy(() -> svc.revokeSession(UUID.randomUUID(), s.getId())).isInstanceOfSatisfying(ApiException.class, e -> { assertThat(e.status().value()).isEqualTo(404); assertThat(e.code()).isEqualTo("SESSION_NOT_FOUND"); });
        assertThat(s.getRevokedAt()).isNull();
        svc.revokeSession(owner, s.getId()); assertThat(s.getRevokedAt()).isNotNull();
        assertThatThrownBy(() -> svc.revokeSession(owner, UUID.randomUUID())).isInstanceOf(ApiException.class);
    }
    @Test void sessionsOfMapsActiveSessions() {
        UUID id = UUID.randomUUID(); Session s = new Session(id, "h", Instant.now(), Instant.now().plusSeconds(100));
        when(sessions.findByUserIdAndRevokedAtIsNullAndExpiresAtAfter(eq(id), any())).thenReturn(List.of(s));
        assertThat(svc.sessionsOf(id)).singleElement().satisfies(v -> assertThat(v.id()).isEqualTo(s.getId()));
        assertThat(svc.sessionsOf(UUID.randomUUID())).isEmpty();
    }
    @Test void meReturnsViewOrNotFound() {
        User u = user("SELLER", "ACTIVE"); when(users.findById(u.getId())).thenReturn(Optional.of(u));
        assertThat(svc.me(u.getId())).satisfies(v -> { assertThat(v.roles()).containsExactly("SELLER"); assertThat(v.email()).isEqualTo("alice@example.com"); });
        assertThatThrownBy(() -> svc.me(UUID.randomUUID())).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("USER_NOT_FOUND"));
    }
}
