package com.shop.notification.api;

import com.shop.common.security.AuthUser;
import com.shop.notification.domain.Entities.*;
import com.shop.notification.service.NotificationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class NotificationController {
    public record TemplateBody(@NotBlank @Size(min = 3, max = 150) String subject, @NotBlank @Size(min = 3, max = 2000) String body, @NotBlank @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    private final NotificationService svc;
    public NotificationController(NotificationService svc) { this.svc = svc; }

    // every signed-in user
    @GetMapping("/api/notifications") public NotificationService.PageResult<Notification> inbox(@AuthenticationPrincipal AuthUser u, @RequestParam(defaultValue = "false") boolean unread, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.inbox(u, unread, page, size); }
    @GetMapping("/api/notifications/unread-count") public Map<String, Long> unread(@AuthenticationPrincipal AuthUser u) { return Map.of("unread", svc.unread(u)); }
    @PostMapping("/api/notifications/{id}/read") @ResponseStatus(HttpStatus.NO_CONTENT) public void read(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { svc.read(u, id); }
    @PostMapping("/api/notifications/read-all") public Map<String, Integer> readAll(@AuthenticationPrincipal AuthUser u) { return Map.of("marked", svc.readAll(u)); }

    // admin / super admin
    @GetMapping("/api/admin/notifications/templates") public List<Template> templates(@AuthenticationPrincipal AuthUser u) { return svc.templates(u); }
    @PutMapping("/api/admin/notifications/templates/{id}") public Template update(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody TemplateBody b) { return svc.updateTemplate(u, id, b.subject(), b.body(), b.status()); }
    @GetMapping("/api/admin/notifications/history") public NotificationService.PageResult<Notification> history(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String channel, @RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.history(u, channel, status, page, size); }
    @GetMapping("/api/admin/notifications/stats") public Map<String, Object> stats(@AuthenticationPrincipal AuthUser u) { return svc.stats(u); }
}
