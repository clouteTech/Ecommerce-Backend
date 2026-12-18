package com.shop.settlement.api;

import com.shop.common.security.AuthUser;
import com.shop.settlement.domain.Entities.*;
import com.shop.settlement.service.SettlementService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class SettlementController {
    public record RuleBody(@NotBlank @Pattern(regexp = "GLOBAL|SELLER") String scopeType, @Size(max = 40) String scopeValue, @NotNull @DecimalMin("0.00") @DecimalMax("50.00") @Digits(integer = 2, fraction = 2) BigDecimal ratePercent) {}
    public record StatusBody(@NotBlank @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}
    public record RunBody(@NotNull Instant periodStart, @NotNull Instant periodEnd) {}
    public record PayBody(@NotBlank @Size(min = 4, max = 60) String bankRef) {}

    private final SettlementService svc;
    public SettlementController(SettlementService svc) { this.svc = svc; }

    // admin / super admin (finance)
    @GetMapping("/api/admin/finance/rules") public List<Rule> rules(@AuthenticationPrincipal AuthUser u) { return svc.ruleList(u); }
    @PostMapping("/api/admin/finance/rules") @ResponseStatus(HttpStatus.CREATED) public Rule createRule(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody RuleBody b) { return svc.createRule(u, b.scopeType(), b.scopeValue(), b.ratePercent()); }
    @PutMapping("/api/admin/finance/rules/{id}/status") public Rule ruleStatus(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody StatusBody b) { return svc.setRuleStatus(u, id, b.status()); }
    @GetMapping("/api/admin/finance/settlements/hold") public SettlementService.HoldInfo hold(@AuthenticationPrincipal AuthUser u) { return svc.hold(u); }
    @PostMapping("/api/admin/finance/settlements/run") public SettlementService.RunResult run(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody RunBody b) { return svc.run(u, b.periodStart(), b.periodEnd()); }
    @GetMapping("/api/admin/finance/settlements") public SettlementService.PageResult<Settlement> settlements(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String sellerId, @RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.adminSettlements(u, sellerId, status, page, size); }
    @GetMapping("/api/admin/finance/settlements/{id}") public SettlementService.SettlementView settlement(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.adminOne(u, id); }
    @PostMapping("/api/admin/finance/settlements/{id}/approve") public SettlementService.SettlementView approve(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.approve(u, id); }
    @PostMapping("/api/admin/finance/settlements/{id}/pay") public SettlementService.SettlementView pay(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody PayBody b) { return svc.markPaid(u, id, b.bankRef()); }
    @PostMapping("/api/admin/finance/settlements/{id}/void") public SettlementService.SettlementView voidIt(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.voidDraft(u, id); }
    @GetMapping("/api/admin/finance/commissions") public SettlementService.PageResult<Commission> commissions(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String sellerId, @RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.adminCommissions(u, sellerId, status, page, size); }
    @GetMapping("/api/admin/finance/payouts") public SettlementService.PageResult<Payout> payouts(@AuthenticationPrincipal AuthUser u, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.adminPayouts(u, page, size); }
    @GetMapping("/api/admin/finance/report") public Map<String, Object> report(@AuthenticationPrincipal AuthUser u) { return svc.platformReport(u); }

    // seller
    @GetMapping("/api/seller/finance/summary") public Map<String, Object> summary(@AuthenticationPrincipal AuthUser u) { return svc.sellerSummary(u); }
    @GetMapping("/api/seller/finance/commissions") public SettlementService.PageResult<Commission> sellerCommissions(@AuthenticationPrincipal AuthUser u, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.sellerCommissions(u, page, size); }
    @GetMapping("/api/seller/finance/settlements") public SettlementService.PageResult<Settlement> sellerSettlements(@AuthenticationPrincipal AuthUser u, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "10") int size) { return svc.sellerSettlements(u, page, size); }
    @GetMapping("/api/seller/finance/settlements/{id}") public SettlementService.SettlementView sellerSettlement(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.sellerOne(u, id); }
    @GetMapping("/api/seller/finance/payouts") public SettlementService.PageResult<Payout> sellerPayouts(@AuthenticationPrincipal AuthUser u, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "10") int size) { return svc.sellerPayouts(u, page, size); }
}
