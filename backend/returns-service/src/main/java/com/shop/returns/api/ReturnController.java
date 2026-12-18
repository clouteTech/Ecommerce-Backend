package com.shop.returns.api;

import com.shop.common.security.AuthUser;
import com.shop.returns.domain.Entities.*;
import com.shop.returns.service.ReturnService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class ReturnController {
    public record ItemBody(@NotNull UUID orderItemId, @Min(1) @Max(100) int quantity) {}
    public record ReturnRequestBody(@NotNull UUID orderId, @NotEmpty @Size(max = 50) List<@Valid ItemBody> items,
                              @NotBlank @Pattern(regexp = "DEFECTIVE|WRONG_ITEM|NOT_AS_DESCRIBED|DAMAGED_IN_TRANSIT|NO_LONGER_NEEDED|OTHER") String reason, @Size(max = 500) String comments) {}
    public record DecisionBody(boolean approve, @Size(max = 300) String note) {}
    public record InspectBody(boolean accept, boolean restock, @Size(max = 300) String note) {}

    private final ReturnService svc;
    public ReturnController(ReturnService svc) { this.svc = svc; }

    // customer
    @PostMapping("/api/customer/returns") @ResponseStatus(HttpStatus.CREATED)
    public List<ReturnService.ReturnView> request(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody ReturnRequestBody b) { return svc.request(u, b.orderId(), b.items().stream().map(i -> new ReturnService.ItemRequest(i.orderItemId(), i.quantity())).toList(), b.reason(), b.comments()); }
    @GetMapping("/api/customer/returns/eligibility") public List<Map<String, Object>> eligible(@AuthenticationPrincipal AuthUser u, @RequestParam UUID orderId) { return svc.eligible(u, orderId); }
    @GetMapping("/api/customer/returns") public ReturnService.PageResult<Ret> mine(@AuthenticationPrincipal AuthUser u, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "10") int size) { return svc.mine(u, page, size); }
    @GetMapping("/api/customer/returns/{id}") public ReturnService.ReturnView myOne(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.myOne(u, id); }
    @PostMapping("/api/customer/returns/{id}/cancel") public ReturnService.ReturnView cancel(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.cancel(u, id); }

    // seller
    @GetMapping("/api/seller/returns") public ReturnService.PageResult<Ret> sellerList(@AuthenticationPrincipal AuthUser u, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "10") int size) { return svc.sellerList(u, page, size); }
    @GetMapping("/api/seller/returns/{id}") public ReturnService.ReturnView sellerOne(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.sellerOne(u, id); }
    @PostMapping("/api/seller/returns/{id}/decision") public ReturnService.ReturnView sellerDecide(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody DecisionBody b) { return svc.decide(u, id, b.approve(), b.note()); }
    @PostMapping("/api/seller/returns/{id}/received") public ReturnService.ReturnView sellerReceived(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.received(u, id); }
    @PostMapping("/api/seller/returns/{id}/inspection") public ReturnService.ReturnView sellerInspect(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody InspectBody b) { return svc.inspect(u, id, b.accept(), b.restock(), b.note()); }

    // admin / super admin
    @GetMapping("/api/admin/returns") public ReturnService.PageResult<Ret> adminList(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.adminList(u, status, page, size); }
    @GetMapping("/api/admin/returns/stats") public Map<String, Long> stats(@AuthenticationPrincipal AuthUser u) { return svc.stats(u); }
    @GetMapping("/api/admin/returns/{id}") public ReturnService.ReturnView adminOne(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.adminOne(u, id); }
    @PostMapping("/api/admin/returns/{id}/decision") public ReturnService.ReturnView adminDecide(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody DecisionBody b) { return svc.decide(u, id, b.approve(), b.note()); }
    @PostMapping("/api/admin/returns/{id}/received") public ReturnService.ReturnView adminReceived(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.received(u, id); }
    @PostMapping("/api/admin/returns/{id}/inspection") public ReturnService.ReturnView adminInspect(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody InspectBody b) { return svc.inspect(u, id, b.accept(), b.restock(), b.note()); }
    @GetMapping("/api/admin/refunds") public ReturnService.PageResult<Refund> refunds(@AuthenticationPrincipal AuthUser u, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.adminRefunds(u, page, size); }
    @PostMapping("/api/admin/refunds/{id}/retry") public ReturnService.ReturnView retry(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.retryRefund(u, id); }

    // internal (settlement)
    @GetMapping("/api/internal/returns/refunds") public List<Map<String, Object>> internalRefunds(@RequestParam Instant from, @RequestParam Instant to) { return svc.completedRefunds(from, to); }
}
