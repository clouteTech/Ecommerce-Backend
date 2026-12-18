package com.shop.identity.validation;

import com.shop.identity.api.AuthDtos.*;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class AuthDtosValidationTest {
    private final Validator v = Validation.buildDefaultValidatorFactory().getValidator();

    private Set<String> invalidFields(Object o) { return v.validate(o).stream().map(x -> x.getPropertyPath().toString()).collect(Collectors.toSet()); }
    private RegisterRequest reg(String username, String email, String phone, String password, String type, String name) { return new RegisterRequest(username, email, phone, password, type, name); }
    private RegisterRequest valid() { return reg("alice_1", "a@example.com", "9876543210", "Passw0rdX", "CUSTOMER", "Alice"); }

    @Test void validRegistrationHasNoViolations() { assertThat(v.validate(valid())).isEmpty(); }
    @Test void phoneIsOptional() { assertThat(v.validate(reg("alice_1", "a@example.com", null, "Passw0rdX", "SELLER", "Alice"))).isEmpty(); }

    @ParameterizedTest @ValueSource(strings = {"ab", "has space", "semi;colon", "emoji😀", "<script>"})
    void usernameRejectsTooShortOrIllegalCharacters(String name) { assertThat(invalidFields(reg(name, "a@example.com", null, "Passw0rdX", "CUSTOMER", "A"))).contains("username"); }

    @Test void usernameLengthBoundaries() {
        assertThat(invalidFields(reg("abc", "a@example.com", null, "Passw0rdX", "CUSTOMER", "A"))).doesNotContain("username");
        assertThat(invalidFields(reg("a".repeat(100), "a@example.com", null, "Passw0rdX", "CUSTOMER", "A"))).doesNotContain("username");
        assertThat(invalidFields(reg("a".repeat(101), "a@example.com", null, "Passw0rdX", "CUSTOMER", "A"))).contains("username");
    }
    @ParameterizedTest @ValueSource(strings = {"", " ", "plain", "a@", "@b.com"})
    void emailMustBeWellFormed(String email) { assertThat(invalidFields(reg("alice", email, null, "Passw0rdX", "CUSTOMER", "A"))).contains("email"); }

    @ParameterizedTest @ValueSource(strings = {"123456789", "1234567890123456", "98765abc10", "+", "98 7654 3210"})
    void phoneMustBeTenToFifteenDigits(String phone) { assertThat(invalidFields(reg("alice", "a@example.com", phone, "Passw0rdX", "CUSTOMER", "A"))).contains("phone"); }
    @ParameterizedTest @ValueSource(strings = {"1234567890", "+919876543210", "123456789012345"})
    void phoneAcceptsValidFormats(String phone) { assertThat(invalidFields(reg("alice", "a@example.com", phone, "Passw0rdX", "CUSTOMER", "A"))).doesNotContain("phone"); }

    @ParameterizedTest @CsvSource({"Short1A", "alllowercase1", "ALLUPPERCASE1", "NoDigitsAtAll"})
    void weakPasswordsAreRejected(String pw) { assertThat(invalidFields(reg("alice", "a@example.com", null, pw, "CUSTOMER", "A"))).contains("password"); }
    @Test void passwordLengthBoundaries() {
        assertThat(invalidFields(reg("alice", "a@example.com", null, "Aa1" + "x".repeat(5), "CUSTOMER", "A"))).doesNotContain("password");   // 8 chars
        assertThat(invalidFields(reg("alice", "a@example.com", null, "Aa1" + "x".repeat(69), "CUSTOMER", "A"))).doesNotContain("password");  // 72 chars
        assertThat(invalidFields(reg("alice", "a@example.com", null, "Aa1" + "x".repeat(70), "CUSTOMER", "A"))).contains("password");        // 73 chars
    }
    @ParameterizedTest @ValueSource(strings = {"ADMIN", "SUPER_ADMIN", "customer", "GUEST", ""})
    void selfRegistrationOnlyAllowsCustomerOrSeller(String type) { assertThat(invalidFields(reg("alice", "a@example.com", null, "Passw0rdX", type, "A"))).contains("userType"); }
    @Test void nullFieldsAreAllReported() { assertThat(invalidFields(reg(null, null, null, null, null, null))).containsExactlyInAnyOrder("username", "email", "password", "userType", "fullName"); }
    @Test void fullNameLongerThan120IsRejected() { assertThat(invalidFields(reg("alice", "a@example.com", null, "Passw0rdX", "CUSTOMER", "n".repeat(121)))).contains("fullName"); }

    @ParameterizedTest @ValueSource(strings = {"12345", "1234567", "abcdef", "12 456", ""})
    void otpMustBeExactlySixDigits(String otp) { assertThat(invalidFields(new VerifyOtpRequest(UUID.randomUUID(), otp))).contains("otp"); }
    @Test void otpAccepts000000AndRejectsNullChallenge() {
        assertThat(v.validate(new VerifyOtpRequest(UUID.randomUUID(), "000000"))).isEmpty();
        assertThat(invalidFields(new VerifyOtpRequest(null, "123456"))).containsExactly("challengeId");
    }
    @Test void mfaCodeMustBeSixDigits() {
        assertThat(invalidFields(new MfaVerifyRequest(UUID.randomUUID(), "12a456"))).contains("code");
        assertThat(v.validate(new MfaVerifyRequest(UUID.randomUUID(), "123456"))).isEmpty();
    }
    @Test void loginRequiresIdentifierAndPassword() {
        assertThat(invalidFields(new LoginRequest(" ", ""))).containsExactlyInAnyOrder("identifier", "password");
        assertThat(v.validate(new LoginRequest("alice", "x"))).isEmpty();
    }
    @Test void forgotPasswordRequiresValidEmail() {
        assertThat(invalidFields(new ForgotPasswordRequest("nope"))).contains("email");
        assertThat(v.validate(new ForgotPasswordRequest("a@b.co"))).isEmpty();
    }
    @Test void resetPasswordAppliesTheSamePolicyAsRegistration() {
        assertThat(invalidFields(new ResetPasswordRequest(UUID.randomUUID(), "123456", "weak"))).contains("newPassword");
        assertThat(v.validate(new ResetPasswordRequest(UUID.randomUUID(), "123456", "Str0ngPass"))).isEmpty();
    }
}
