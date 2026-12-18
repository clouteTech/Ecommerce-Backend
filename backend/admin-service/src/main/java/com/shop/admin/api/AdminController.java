package com.shop.admin.api;

import com.shop.admin.domain.Entities.*;
import com.shop.admin.service.AdminService;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class AdminController {

    public record CreateBody(@NotBlank @Size(min = 2, max = 120) String fullName,
                             @NotBlank @Size(min = 3, max = 100) @Pattern(regexp = "^[A-Za-z0-9_.-]+$") String username,
                             @NotBlank @Email String email, @Pattern(regexp = "^$|^\\+?[0-9]{10,15}$") String phone) {}
    public record RenameBody(@NotBlank @Size(min = 2, max = 120) String fullName, int version) {}
    public record StatusBody(@NotBlank @Pattern(regexp = "ACTIVE|SUSPENDED") String status, @NotBlank @Size(min = 3, max = 300) String reason) {}
    public record AssignBody(@NotBlank String scopeType, @NotNull UUID scopeValue) {}

    private final AdminService svc;
    public AdminController(AdminService svc) { this.svc = svc; }

    @PostMapping("/api/super-admin/admins")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminProfile create(@AuthenticationPrincipal AuthUser u, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody CreateBody b) {
        if (key == null || key.length() < 8 || key.length() > 80) throw ApiException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key header (8-80 chars) is required");
        return svc.create(u, new AdminService.CreateAdminRequest(b.fullName(), b.username(), b.email(), b.phone()), key);
    }

    @GetMapping("/api/super-admin/admins")
    public Map<String, Object> list(@RequestParam(required = false) String status, @RequestParam(required = false) String q,
                                    @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        var p = svc.list(status, q, page, size);
        return Map.of("items", p.getContent(), "page", p.getNumber(), "size", p.getSize(), "total", p.getTotalElements(), "totalPages", p.getTotalPages());
    }

    @GetMapping("/api/super-admin/admins/stats")
    public Map<String, Object> stats() { return svc.stats(); }

    @GetMapping("/api/super-admin/admins/{id}")
    public Map<String, Object> detail(@PathVariable UUID id) { return svc.detail(id); }

    @PutMapping("/api/super-admin/admins/{id}")
    public AdminProfile rename(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody RenameBody b) { return svc.rename(u, id, b.fullName(), b.version()); }

    @PostMapping("/api/super-admin/admins/{id}/resend-invitation")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resend(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { svc.resendInvitation(u, id); }

    @PatchMapping("/api/super-admin/admins/{id}/status")
    public AdminProfile status(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody StatusBody b) { return svc.changeStatus(u, id, b.status(), b.reason()); }

    @PostMapping("/api/super-admin/admins/{id}/assignments")
    @ResponseStatus(HttpStatus.CREATED)
    public Assignment assign(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody AssignBody b) { return svc.assign(u, id, b.scopeType(), b.scopeValue()); }

    @DeleteMapping("/api/super-admin/admins/{id}/assignments/{aid}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @PathVariable UUID aid) { svc.revokeAssignment(u, id, aid); }

    /** The signed-in Admin/Super Admin's own profile and scopes. */
    @GetMapping("/api/admin/me")
    public Map<String, Object> me(@AuthenticationPrincipal AuthUser u) { return svc.me(u); }
}