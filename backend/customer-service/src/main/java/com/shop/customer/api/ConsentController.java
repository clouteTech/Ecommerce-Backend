package com.shop.customer.api;

import com.shop.common.security.AuthUser;
import com.shop.customer.service.ConsentService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class ConsentController {
    public record ChangeBody(@NotBlank @Size(max = 20) String version, boolean granted, @Pattern(regexp = "REGISTRATION|PROFILE|CHECKOUT") String source) {}
    public record PublishBody(@NotBlank @Pattern(regexp = "PRIVACY|TERMS|MARKETING") String consentType, @NotBlank @Pattern(regexp = "^[0-9A-Za-z._-]{1,20}$") String version, @NotBlank @Size(min = 3, max = 120) String title, @NotBlank @Size(min = 20, max = 4000) String content) {}

    private final ConsentService svc;
    public ConsentController(ConsentService svc) { this.svc = svc; }

    private static String ip(HttpServletRequest r) { String f = r.getHeader("X-Forwarded-For"); return f != null && !f.isBlank() ? f.split(",")[0].trim() : r.getRemoteAddr(); }

    @GetMapping("/api/customer/consents") public List<ConsentService.Mine> mine(@AuthenticationPrincipal AuthUser u) { return svc.mine(u); }
    @PutMapping("/api/customer/consents/{type}") public ConsentService.Mine change(@AuthenticationPrincipal AuthUser u, @PathVariable String type, @Valid @RequestBody ChangeBody b, HttpServletRequest req) { return svc.change(u, type, b.version(), b.granted(), b.source(), ip(req)); }
    @GetMapping("/api/customer/consents/history") public List<ConsentService.Entry> history(@AuthenticationPrincipal AuthUser u) { return svc.history(u); }

    @GetMapping("/api/admin/consents/documents") public List<ConsentService.Document> documents(@AuthenticationPrincipal AuthUser u) { return svc.documents(u); }
    @PostMapping("/api/admin/consents/documents") @ResponseStatus(HttpStatus.CREATED) public ConsentService.Document publish(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody PublishBody b) { return svc.publish(u, b.consentType(), b.version(), b.title(), b.content()); }
    @GetMapping("/api/admin/consents/stats") public Map<String, Object> stats(@AuthenticationPrincipal AuthUser u) { return svc.stats(u); }
    @GetMapping("/api/admin/customers/{id}/consents") public Map<String, Object> ofCustomer(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.ofCustomer(u, id); }

    @GetMapping("/api/internal/customer/{userId}/consents/status") public ConsentService.Status status(@PathVariable UUID userId) { return svc.statusOfUser(userId); }
}
