package com.shop.payment.api;

import com.shop.common.security.AuthUser;
import com.shop.payment.domain.Entities.*;
import com.shop.payment.service.PaymentService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class PaymentController {
    public record InitBody(@NotNull UUID orderId) {}
    public record SimBody(@NotBlank @Pattern(regexp = "SUCCESS|FAILURE") String outcome) {}
    public record RefundBody(@NotNull UUID orderId, @NotNull @DecimalMin("0.01") BigDecimal amount, @NotBlank @Size(max = 300) String reason, UUID returnId, @Size(max = 60) String refundRef) {}

    private final PaymentService svc;
    public PaymentController(PaymentService svc) { this.svc = svc; }

    @PostMapping("/api/customer/payments") @ResponseStatus(HttpStatus.CREATED) public PaymentService.Initiated initiate(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody InitBody b) { return svc.initiate(u, b.orderId()); }
    @PostMapping("/api/customer/payments/{id}/simulate") public PaymentService.Initiated simulate(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody SimBody b) { return svc.simulate(u, id, b.outcome()); }
    @GetMapping("/api/customer/payments") public List<Payment> forOrder(@AuthenticationPrincipal AuthUser u, @RequestParam UUID orderId) { return svc.forOrder(u, orderId); }

    /** Public: authenticated by the HMAC signature in X-Signature. */
    @PostMapping("/api/payments/webhook") public Map<String, String> webhook(@RequestBody String body, @RequestHeader(value = "X-Signature", required = false) String signature) { return svc.webhook(body, signature); }

    @GetMapping("/api/admin/payments") public PaymentService.PageResult<Payment> list(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.adminList(u, status, page, size); }
    @GetMapping("/api/admin/payments/report") public Map<String, Object> report(@AuthenticationPrincipal AuthUser u) { return svc.report(u); }
    @GetMapping("/api/admin/payments/refunds") public PaymentService.PageResult<Refund> refunds(@AuthenticationPrincipal AuthUser u, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.adminRefunds(u, page, size); }
    @GetMapping("/api/admin/payments/{id}") public Map<String, Object> detail(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.adminDetail(u, id); }

    public record CodBody(@NotNull UUID orderId, @NotNull UUID userId, @NotNull @DecimalMin("0.01") BigDecimal amount) {}
    @PostMapping("/api/internal/payments/cod-collected") @ResponseStatus(HttpStatus.CREATED)
    public Payment cod(@Valid @RequestBody CodBody b) { return svc.codCollected(b.orderId(), b.userId(), b.amount()); }

    @PostMapping("/api/internal/payments/refund") @ResponseStatus(HttpStatus.CREATED)
    public Refund refund(@Valid @RequestBody RefundBody b) { return svc.refund(b.orderId(), b.amount(), b.reason(), b.returnId(), b.refundRef()); }
}
