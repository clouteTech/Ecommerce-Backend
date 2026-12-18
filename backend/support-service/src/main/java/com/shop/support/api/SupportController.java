package com.shop.support.api;

import com.shop.common.security.AuthUser;
import com.shop.support.service.SupportService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class SupportController {
    public record CreateBody(@NotBlank @Pattern(regexp = "^[A-Za-z][A-Za-z0-9_]{1,19}$") String category, @NotBlank @Size(min = 5, max = 150) String subject, @NotBlank @Size(min = 10, max = 4000) String message, @Size(max = 30) String orderNumber) {}
    public record ReplyBody(@NotBlank @Size(min = 2, max = 4000) String body) {}
    public record StaffReplyBody(@NotBlank @Size(min = 2, max = 4000) String body, boolean internal) {}
    public record AssignBody(UUID assignTo, @Size(max = 200) String note) {}
    public record StatusBody(@NotBlank @Pattern(regexp = "OPEN|IN_PROGRESS|WAITING_CUSTOMER|RESOLVED|CLOSED") String status) {}
    public record PriorityBody(@NotBlank @Pattern(regexp = "LOW|NORMAL|HIGH|URGENT") String priority) {}

    private final SupportService svc;
    public SupportController(SupportService svc) { this.svc = svc; }

    // customers and sellers: the same operations under their own prefix; the ticket always belongs to the signed-in user
    @GetMapping({"/api/customer/support/categories", "/api/seller/support/categories"}) public List<SupportService.Category> categories(@AuthenticationPrincipal AuthUser u) { return svc.categories(u); }
    @PostMapping({"/api/customer/support/tickets", "/api/seller/support/tickets"}) @ResponseStatus(HttpStatus.CREATED) public SupportService.View create(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody CreateBody b) { return svc.create(u, b.category(), b.subject(), b.message(), b.orderNumber()); }
    @GetMapping({"/api/customer/support/tickets", "/api/seller/support/tickets"}) public SupportService.PageResult<SupportService.Ticket> mine(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "10") int size) { return svc.mine(u, status, page, size); }
    @GetMapping({"/api/customer/support/tickets/{id}", "/api/seller/support/tickets/{id}"}) public SupportService.View one(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.getMine(u, id); }
    @PostMapping({"/api/customer/support/tickets/{id}/messages", "/api/seller/support/tickets/{id}/messages"}) public SupportService.View reply(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody ReplyBody b) { return svc.reply(u, id, b.body()); }
    @PostMapping({"/api/customer/support/tickets/{id}/close", "/api/seller/support/tickets/{id}/close"}) public SupportService.View close(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.close(u, id); }

    // staff
    @GetMapping("/api/admin/support/tickets") public SupportService.PageResult<SupportService.Ticket> list(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String status, @RequestParam(required = false) String category, @RequestParam(required = false) String assigned, @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.staffList(u, status, category, assigned, q, page, size); }
    @GetMapping("/api/admin/support/stats") public Map<String, Object> stats(@AuthenticationPrincipal AuthUser u) { return svc.stats(u); }
    @GetMapping("/api/admin/support/categories") public List<SupportService.Category> adminCategories(@AuthenticationPrincipal AuthUser u) { return svc.allCategories(u); }
    @GetMapping("/api/admin/support/tickets/{id}") public SupportService.View adminOne(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.staffGet(u, id); }
    @PostMapping("/api/admin/support/tickets/{id}/messages") public SupportService.View adminReply(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody StaffReplyBody b) { return svc.staffReply(u, id, b.body(), b.internal()); }
    @PostMapping("/api/admin/support/tickets/{id}/assign") public SupportService.View assign(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody AssignBody b) { return svc.assign(u, id, b.assignTo(), b.note()); }
    @PutMapping("/api/admin/support/tickets/{id}/status") public SupportService.View status(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody StatusBody b) { return svc.setStatus(u, id, b.status()); }
    @PutMapping("/api/admin/support/tickets/{id}/priority") public SupportService.View priority(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody PriorityBody b) { return svc.setPriority(u, id, b.priority()); }
}
