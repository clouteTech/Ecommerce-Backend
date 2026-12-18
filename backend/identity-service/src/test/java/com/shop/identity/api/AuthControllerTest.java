package com.shop.identity.api;

import com.shop.common.security.JwtService;
import com.shop.common.web.ApiException;
import com.shop.identity.IdentityApplication;
import com.shop.identity.api.AuthDtos.*;
import com.shop.identity.config.SecurityConfig;
import com.shop.identity.service.AuthService;
import com.shop.identity.service.AuthService.Session2;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = AuthController.class)
@Import({SecurityConfig.class, IdentityApplication.class})
@TestPropertySource(properties = {
        "app.jwt-secret=identity-test-secret-0123456789abcdef-xyz", "app.access-ttl-seconds=900", "app.refresh-ttl-days=7",
        "app.data-encryption-key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=", "app.cookie-secure=true", "app.login-max-attempts=5", "app.lock-minutes=15",
        "app.otp-ttl-minutes=10", "app.mail-from=no-reply@test", "app.authz-url=http://localhost:1", "app.internal-api-key=identity-internal-key-123"})
class AuthControllerTest {
    private static final String SECRET = "identity-test-secret-0123456789abcdef-xyz";
    @Autowired MockMvc mvc;
    @MockitoBean AuthService auth;

    private final JwtService jwt = new JwtService(SECRET, 900);
    private final UUID userId = UUID.randomUUID();
    private String bearer() { return "Bearer " + jwt.issue(userId, "CUSTOMER", List.of("CUSTOMER")); }

    private static final String VALID_REGISTER = "{\"username\":\"alice_1\",\"email\":\"alice@example.com\",\"phone\":\"9876543210\",\"password\":\"Passw0rdX\",\"userType\":\"CUSTOMER\",\"fullName\":\"Alice\"}";

    private Session2 loggedIn() {
        UserView u = new UserView(userId, "alice", "a@x.com", "CUSTOMER", "ACTIVE", List.of("CUSTOMER"));
        return new Session2(new AuthResponse(false, null, "access.jwt.token", 900L, u), "raw-refresh-token");
    }

    // ---------- public endpoints ----------
    @Test void registerReturns201WithChallenge() throws Exception {
        UUID c = UUID.randomUUID();
        when(auth.register(any())).thenReturn(new ChallengeResponse(c, 600));
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(VALID_REGISTER))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.challengeId").value(c.toString())).andExpect(jsonPath("$.expiresInSeconds").value(600));
    }

    @Test void registerRejectsEmptyBodyWithAllMandatoryFieldErrors() throws Exception {
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors.username").exists()).andExpect(jsonPath("$.fieldErrors.email").exists())
                .andExpect(jsonPath("$.fieldErrors.password").exists()).andExpect(jsonPath("$.fieldErrors.userType").exists()).andExpect(jsonPath("$.fieldErrors.fullName").exists());
        verifyNoInteractions(auth);
    }

    @Test void registerCannotCreateAdminAccounts() throws Exception {
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(VALID_REGISTER.replace("CUSTOMER", "SUPER_ADMIN")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors.userType").exists());
        verifyNoInteractions(auth);
    }

    @Test void registerDuplicateEmailIs409() throws Exception {
        when(auth.register(any())).thenThrow(ApiException.conflict("EMAIL_TAKEN", "Email already registered"));
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(VALID_REGISTER))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMAIL_TAKEN"));
    }

    @Test void databaseUniqueViolationBecomesGeneric409WithoutLeakingSql() throws Exception {
        when(auth.register(any())).thenThrow(new org.springframework.dao.DataIntegrityViolationException("duplicate key value violates unique constraint uq_users_email"));
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(VALID_REGISTER))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DATA_CONFLICT"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("uq_users_email"))));
    }

    @Test void verifyOtpReturns204() throws Exception {
        mvc.perform(post("/api/auth/verify-otp").contentType(MediaType.APPLICATION_JSON).content("{\"challengeId\":\"" + UUID.randomUUID() + "\",\"otp\":\"123456\"}"))
                .andExpect(status().isNoContent());
        verify(auth).verifyOtp(any());
    }

    @Test void verifyOtpRejectsNonSixDigitCodeAndBadUuid() throws Exception {
        mvc.perform(post("/api/auth/verify-otp").contentType(MediaType.APPLICATION_JSON).content("{\"challengeId\":\"" + UUID.randomUUID() + "\",\"otp\":\"12345\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/auth/verify-otp").contentType(MediaType.APPLICATION_JSON).content("{\"challengeId\":\"nope\",\"otp\":\"123456\"}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        verifyNoInteractions(auth);
    }

    @Test void loginSetsHttpOnlyStrictRefreshCookieAndNeverPutsItInBody() throws Exception {
        when(auth.login(any(), any())).thenReturn(loggedIn());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("{\"identifier\":\"alice\",\"password\":\"Passw0rdX\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accessToken").value("access.jwt.token")).andExpect(jsonPath("$.user.email").value("a@x.com"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("raw-refresh-token"))))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("refresh_token=raw-refresh-token"), org.hamcrest.Matchers.containsString("HttpOnly"),
                        org.hamcrest.Matchers.containsString("Secure"), org.hamcrest.Matchers.containsString("SameSite=Strict"), org.hamcrest.Matchers.containsString("Path=/api/auth"),
                        org.hamcrest.Matchers.containsString("Max-Age=604800"))));
    }

    @Test void mfaChallengeResponseDoesNotSetACookie() throws Exception {
        UUID c = UUID.randomUUID();
        when(auth.login(any(), any())).thenReturn(new Session2(new AuthResponse(true, c, null, null, null), null));
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("{\"identifier\":\"admin\",\"password\":\"x\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.mfaRequired").value(true)).andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    }

    @Test void loginRejectsBlankIdentifierAndPassword() throws Exception {
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("{\"identifier\":\"\",\"password\":\"\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors.identifier").exists()).andExpect(jsonPath("$.fieldErrors.password").exists());
    }

    @Test void invalidCredentialsIs401AndLockedAccountIs423() throws Exception {
        when(auth.login(any(), any())).thenThrow(ApiException.unauthorized("INVALID_CREDENTIALS", "Invalid credentials"))
                .thenThrow(new ApiException(org.springframework.http.HttpStatus.LOCKED, "ACCOUNT_LOCKED", "locked"));
        String body = "{\"identifier\":\"alice\",\"password\":\"bad\"}";
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isLocked()).andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"));
    }

    @Test void mfaVerifyRequiresSixDigitCode() throws Exception {
        mvc.perform(post("/api/auth/mfa/verify").contentType(MediaType.APPLICATION_JSON).content("{\"challengeId\":\"" + UUID.randomUUID() + "\",\"code\":\"abc123\"}")).andExpect(status().isBadRequest());
    }

    @Test void mfaVerifySuccessIssuesCookie() throws Exception {
        when(auth.verifyMfa(any())).thenReturn(loggedIn());
        mvc.perform(post("/api/auth/mfa/verify").contentType(MediaType.APPLICATION_JSON).content("{\"challengeId\":\"" + UUID.randomUUID() + "\",\"code\":\"123456\"}"))
                .andExpect(status().isOk()).andExpect(header().exists(HttpHeaders.SET_COOKIE));
    }

    // ---------- cookie endpoints: CSRF header ----------
    @Test void refreshWithoutAjaxHeaderIsForbidden() throws Exception {
        mvc.perform(post("/api/auth/refresh").cookie(new Cookie("refresh_token", "t"))).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_CHECK_FAILED"));
        verifyNoInteractions(auth);
    }

    @Test void refreshPassesCookieValueToServiceAndRotatesCookie() throws Exception {
        when(auth.refresh("old-token")).thenReturn(loggedIn());
        mvc.perform(post("/api/auth/refresh").header("X-Requested-With", "XMLHttpRequest").cookie(new Cookie("refresh_token", "old-token")))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.SET_COOKIE, org.hamcrest.Matchers.containsString("refresh_token=raw-refresh-token")));
        verify(auth).refresh("old-token");
    }

    @Test void refreshWithoutCookiePassesNullAndServiceRejects() throws Exception {
        when(auth.refresh(null)).thenThrow(ApiException.unauthorized("NO_REFRESH_TOKEN", "Not signed in"));
        mvc.perform(post("/api/auth/refresh").header("X-Requested-With", "XMLHttpRequest")).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("NO_REFRESH_TOKEN"));
    }

    @Test void logoutClearsCookieWithZeroMaxAge() throws Exception {
        mvc.perform(post("/api/auth/logout").header("X-Requested-With", "XMLHttpRequest").cookie(new Cookie("refresh_token", "t")))
                .andExpect(status().isNoContent()).andExpect(header().string(HttpHeaders.SET_COOKIE, org.hamcrest.Matchers.containsString("Max-Age=0")));
        verify(auth).logout("t");
    }

    @Test void logoutWithoutAjaxHeaderIsForbidden() throws Exception {
        mvc.perform(post("/api/auth/logout")).andExpect(status().isForbidden());
        verify(auth, never()).logout(any());
    }

    @Test void forgotPasswordValidatesEmailAndReturnsChallenge() throws Exception {
        mvc.perform(post("/api/auth/forgot-password").contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"not-an-email\"}")).andExpect(status().isBadRequest());
        when(auth.forgotPassword("a@x.com")).thenReturn(new ChallengeResponse(UUID.randomUUID(), 600));
        mvc.perform(post("/api/auth/forgot-password").contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"a@x.com\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.expiresInSeconds").value(600));
    }

    @Test void resetPasswordEnforcesPasswordPolicy() throws Exception {
        String c = UUID.randomUUID().toString();
        for (String weak : List.of("short1A", "alllowercase1", "ALLUPPERCASE1", "NoDigitsHere")) {
            mvc.perform(post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON).content("{\"challengeId\":\"" + c + "\",\"otp\":\"123456\",\"newPassword\":\"" + weak + "\"}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors.newPassword").exists());
        }
        verifyNoInteractions(auth);
        mvc.perform(post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON).content("{\"challengeId\":\"" + c + "\",\"otp\":\"123456\",\"newPassword\":\"Str0ngPass\"}")).andExpect(status().isNoContent());
    }

    // ---------- authenticated endpoints ----------
    @Test void meRequiresAuthentication() throws Exception {
        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/sessions")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/auth/sessions/{id}", UUID.randomUUID())).andExpect(status().isUnauthorized());
        verifyNoInteractions(auth);
    }

    @Test void expiredAndForgedTokensAreRejected() throws Exception {
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + new JwtService(SECRET, -30).issue(userId, "CUSTOMER", List.of("CUSTOMER")))).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + new JwtService("another-secret-another-secret-0123456789", 900).issue(userId, "CUSTOMER", List.of("CUSTOMER")))).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer garbage")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").header("Authorization", "Basic abc")).andExpect(status().isUnauthorized());
    }

    @Test void meReturnsTheCallerFromTheTokenSubject() throws Exception {
        when(auth.me(userId)).thenReturn(new UserView(userId, "alice", "a@x.com", "CUSTOMER", "ACTIVE", List.of("CUSTOMER")));
        mvc.perform(get("/api/auth/me").header("Authorization", bearer())).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(userId.toString())).andExpect(jsonPath("$.roles[0]").value("CUSTOMER"));
    }

    @Test void sessionsListMayBeEmpty() throws Exception {
        when(auth.sessionsOf(userId)).thenReturn(List.of());
        mvc.perform(get("/api/auth/sessions").header("Authorization", bearer())).andExpect(status().isOk()).andExpect(content().json("[]"));
    }

    @Test void revokeSessionRejectsInvalidUuidAndMapsNotFound() throws Exception {
        mvc.perform(delete("/api/auth/sessions/{id}", "abc").header("Authorization", bearer())).andExpect(status().isBadRequest());
        UUID sid = UUID.randomUUID();
        doThrow(ApiException.notFound("SESSION_NOT_FOUND", "Session not found")).when(auth).revokeSession(userId, sid);
        mvc.perform(delete("/api/auth/sessions/{id}", sid).header("Authorization", bearer())).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SESSION_NOT_FOUND"));
    }

    @Test void revokeSessionSuccessIs204() throws Exception {
        UUID sid = UUID.randomUUID();
        mvc.perform(delete("/api/auth/sessions/{id}", sid).header("Authorization", bearer())).andExpect(status().isNoContent());
        verify(auth).revokeSession(eq(userId), eq(sid));
    }

    @Test void internalEndpointsAreClosedToJwtHolders() throws Exception {
        mvc.perform(get("/api/internal/anything").header("Authorization", bearer())).andExpect(status().isForbidden());
        mvc.perform(get("/api/internal/anything")).andExpect(status().isUnauthorized());
    }
}
