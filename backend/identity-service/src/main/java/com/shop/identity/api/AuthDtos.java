package com.shop.identity.api;

import jakarta.validation.constraints.*;

import java.util.List;
import java.util.UUID;

public final class AuthDtos {
    private AuthDtos() {}

    public record RegisterRequest(
            @NotBlank @Size(min = 3, max = 100) @Pattern(regexp = "^[A-Za-z0-9_.-]+$", message = "letters, digits, _ . - only") String username,
            @NotBlank @Email @Size(max = 255) String email,
            @Pattern(regexp = "^\\+?[0-9]{10,15}$", message = "must be 10-15 digits") String phone,
            @NotBlank @Size(min = 8, max = 72)
            @Pattern(regexp = "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d).+$", message = "needs upper, lower case and a digit") String password,
            @NotBlank @Pattern(regexp = "CUSTOMER|SELLER", message = "must be CUSTOMER or SELLER") String userType,
            @NotBlank @Size(max = 120) String fullName) {}

    public record VerifyOtpRequest(@NotNull UUID challengeId, @NotBlank @Pattern(regexp = "^[0-9]{6}$") String otp) {}

    public record LoginRequest(@NotBlank String identifier, @NotBlank String password) {}

    public record MfaVerifyRequest(@NotNull UUID challengeId, @NotBlank @Pattern(regexp = "^[0-9]{6}$") String code) {}

    public record ForgotPasswordRequest(@NotBlank @Email String email) {}

    public record ResetPasswordRequest(
            @NotNull UUID challengeId,
            @NotBlank @Pattern(regexp = "^[0-9]{6}$") String otp,
            @NotBlank @Size(min = 8, max = 72)
            @Pattern(regexp = "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d).+$", message = "needs upper, lower case and a digit") String newPassword) {}

    public record SessionView(UUID id, java.time.Instant createdAt, java.time.Instant lastUsedAt, java.time.Instant expiresAt) {}

    public record ChallengeResponse(UUID challengeId, long expiresInSeconds) {}

    public record UserView(UUID id, String username, String email, String userType, String status, List<String> roles) {}

    /** Either an MFA challenge (mfaRequired=true) or a finished login (accessToken set). */
    public record AuthResponse(boolean mfaRequired, UUID challengeId, String accessToken, Long expiresIn, UserView user) {}
}
