package com.shop.identity.api;

import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.identity.domain.Entities.User;
import com.shop.identity.domain.repo.UserRepository;
import com.shop.identity.service.AuthService;
import com.shop.identity.service.AuthzClient;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** User management for Admin / Super Admin. Which accounts an Admin may touch is decided by ABAC in the Authorization Service. */
@RestController
@RequestMapping("/api/admin/users")
@PreAuthorize("hasAnyRole('ADMIN','SUPER_ADMIN')")
public class UserAdminController {

    public record UserRow(UUID id, String username, String email, String phone, String userType, String status, Instant createdAt, Instant lockedUntil) {}
    public record PageOf<T>(List<T> items, int page, int size, long total) {}
    public record StatusRequest(@NotBlank @Pattern(regexp = "ACTIVE|SUSPENDED") String status) {}

    private final UserRepository users;
    private final AuthzClient authz;
    private final AuthService auth;

    public UserAdminController(UserRepository users, AuthzClient authz, AuthService auth) { this.users = users; this.authz = authz; this.auth = auth; }

    @GetMapping
    public PageOf<UserRow> list(@AuthenticationPrincipal AuthUser actor, @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String type,
                                @RequestParam(defaultValue = "") String status, @RequestParam(defaultValue = "0") int page,
                                @RequestParam(defaultValue = "20") int size) {
        // "may this caller manage accounts at all": the default ADMIN policy is scoped to customer and seller accounts
        var d = authz.check(actor.userId(), actor.userType(), "MANAGE_USERS", Map.of("target.userType", "CUSTOMER", "request.method", "GET"));
        if (!d.allowed()) throw ApiException.forbidden("PERMISSION_DENIED", "You do not have the MANAGE_USERS permission");
        var p = users.search(type, status, "%" + q.trim().toLowerCase() + "%",
                PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100), Sort.by("createdAt").descending()));
        return new PageOf<>(p.getContent().stream().map(UserAdminController::row).toList(), p.getNumber(), p.getSize(), p.getTotalElements());
    }

    @PatchMapping("/{id}/status")
    @Transactional
    public UserRow setStatus(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id, @Valid @RequestBody StatusRequest r) {
        User target = users.findById(id).filter(u -> u.getDeletedAt() == null).orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "User not found"));
        if (target.getId().equals(actor.userId())) throw ApiException.forbidden("SELF_CHANGE", "You cannot change your own status");
        if ("SUPER_ADMIN".equals(target.getUserType())) throw ApiException.forbidden("SUPER_ADMIN_LOCKED", "A Super Admin account cannot be suspended");
        if ("PENDING_VERIFICATION".equals(target.getStatus())) throw ApiException.conflict("NOT_VERIFIED", "The account has not been verified yet");
        var d = authz.check(actor.userId(), actor.userType(), "MANAGE_USERS", Map.of("target.userType", target.getUserType(), "request.method", "PATCH"));
        if (!d.allowed()) throw ApiException.forbidden("POLICY_DENIED", "Your role may not manage this kind of account (" + d.reason() + ")");
        target.setStatus(r.status());
        if ("ACTIVE".equals(r.status())) { target.setLockedUntil(null); target.setFailedLoginCount(0); }
        users.save(target);
        if ("SUSPENDED".equals(r.status())) auth.revokeAll(target.getId()); // suspended users are signed out everywhere
        return row(target);
    }

    private static UserRow row(User u) {
        return new UserRow(u.getId(), u.getUsername(), u.getEmail(), u.getPhone(), u.getUserType(), u.getStatus(), u.getCreatedAt(), u.getLockedUntil());
    }
}