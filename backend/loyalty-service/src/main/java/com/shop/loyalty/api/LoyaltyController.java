package com.shop.loyalty.api;

import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.loyalty.service.LoyaltyService;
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
public class LoyaltyController {
    public record RedeemBody(@NotNull UUID rewardId) {}
    public record RewardBody(@NotBlank @Size(min = 2, max = 80) String name, @Size(max = 200) String description, @Min(1) @Max(1000000) int pointsCost, @NotNull @DecimalMin("1") @Digits(integer = 8, fraction = 2) BigDecimal value, @Min(1) @Max(365) int validDays) {}
    public record StatusBody(@NotBlank @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}
    public record AdjustBody(@NotNull UUID userId, @Min(-100000) @Max(100000) int points, @NotBlank @Size(min = 5, max = 200) String reason) {}

    private final LoyaltyService svc;
    public LoyaltyController(LoyaltyService svc) { this.svc = svc; }

    @GetMapping("/api/customer/loyalty") public LoyaltyService.Account mine(@AuthenticationPrincipal AuthUser u) { return svc.account(u.userId()); }
    @GetMapping("/api/customer/loyalty/transactions") public LoyaltyService.PageResult<LoyaltyService.Tx> txs(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String type, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.transactions(u.userId(), type, page, size); }
    @GetMapping("/api/customer/loyalty/rules") public Map<String, Object> rules() { return svc.rules(); }
    @GetMapping("/api/admin/loyalty/rules") public Map<String, Object> adminRules(@AuthenticationPrincipal AuthUser u) { svc.require(u, "VIEW_REPORTS", Map.of()); return svc.rules(); }
    @GetMapping("/api/customer/loyalty/rewards") public List<LoyaltyService.Reward> rewards() { return svc.rewards(true); }
    @PostMapping("/api/customer/loyalty/redeem") @ResponseStatus(HttpStatus.CREATED)
    public LoyaltyService.Redemption redeem(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody RedeemBody b, @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        if (key == null || !key.matches("^[A-Za-z0-9_-]{8,60}$")) throw ApiException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "Send an Idempotency-Key header of 8 to 60 letters, digits, - or _");
        return svc.redeem(u.userId(), b.rewardId(), key);
    }

    @GetMapping("/api/admin/loyalty/stats") public Map<String, Object> stats(@AuthenticationPrincipal AuthUser u) { return svc.stats(u); }
    @GetMapping("/api/admin/loyalty/accounts") public LoyaltyService.PageResult<Map<String, Object>> accounts(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.accounts(u, q, page, size); }
    @GetMapping("/api/admin/loyalty/accounts/{userId}") public Map<String, Object> account(@AuthenticationPrincipal AuthUser u, @PathVariable UUID userId) { return svc.accountForAdmin(u, userId); }
    @PostMapping("/api/admin/loyalty/adjust") public LoyaltyService.Account adjust(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody AdjustBody b) { if (b.points() == 0) throw ApiException.badRequest("POINTS_ZERO", "Enter a number of points other than zero"); return svc.adjust(u, b.userId(), b.points(), b.reason()); }
    @GetMapping("/api/admin/loyalty/rewards") public List<LoyaltyService.Reward> allRewards(@AuthenticationPrincipal AuthUser u) { svc.require(u, "VIEW_REPORTS", Map.of()); return svc.rewards(false); }
    @PostMapping("/api/admin/loyalty/rewards") @ResponseStatus(HttpStatus.CREATED) public LoyaltyService.Reward createReward(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody RewardBody b) { return svc.createReward(u, b.name(), b.description(), b.pointsCost(), b.value(), b.validDays()); }
    @PutMapping("/api/admin/loyalty/rewards/{id}/status") public LoyaltyService.Reward rewardStatus(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody StatusBody b) { return svc.setRewardStatus(u, id, b.status()); }
}
