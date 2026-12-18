package com.shop.admin.api;

import com.shop.admin.service.Downstream;
import com.shop.admin.service.InvitationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Public endpoints (the invitation token is the credential). Tokens travel in the body, never the URL, so they stay out of logs. */
@RestController
@RequestMapping("/api/invitations")
public class InvitationController {
    public record TokenBody(@NotBlank @Size(max = 100) String token) {}
    public record AcceptBody(@NotBlank @Size(max = 100) String token,
                             @NotBlank @Size(min = 8, max = 72) @Pattern(regexp = "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d).+$", message = "needs upper, lower case and a digit") String password) {}
    public record ConfirmBody(@NotBlank @Size(max = 100) String token, @NotBlank @Pattern(regexp = "^[0-9]{6}$") String code) {}

    private final InvitationService svc;
    public InvitationController(InvitationService svc) { this.svc = svc; }

    @PostMapping("/validate") public Map<String, Object> validate(@Valid @RequestBody TokenBody b) { return svc.validate(b.token()); }
    @PostMapping("/accept") public Downstream.MfaSetup accept(@Valid @RequestBody AcceptBody b) { return svc.accept(b.token(), b.password()); }
    @PostMapping("/confirm-mfa") public Map<String, String> confirm(@Valid @RequestBody ConfirmBody b) { svc.confirm(b.token(), b.code()); return Map.of("status", "ACTIVE"); }
}