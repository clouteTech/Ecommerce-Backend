package com.shop.shipping.api;

import com.shop.common.security.AuthUser;
import com.shop.shipping.service.LabelService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@RestController @org.springframework.validation.annotation.Validated
public class LabelController {
    public record LabelBody(@Min(1) @Max(50000) int weightGrams) {}
    public record CancelBody(@NotBlank @Size(min = 3, max = 200) String reason) {}
    public record RuleBody(@NotBlank @Pattern(regexp = "^[A-Za-z0-9_-]{2,20}$") String carrier, @Size(max = 60) String destinationState, @Min(0) int weightMinGrams, @Min(1) int weightMaxGrams, @NotNull @DecimalMin("0") @Digits(integer = 10, fraction = 2) BigDecimal baseRate) {}
    public record RuleStatus(@NotBlank @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    private final LabelService svc;
    public LabelController(LabelService svc) { this.svc = svc; }

    @PostMapping("/api/seller/shipments/{id}/label") @ResponseStatus(HttpStatus.CREATED) public LabelService.LabelView generate(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody LabelBody b) { return svc.generate(u, id, b.weightGrams()); }
    @GetMapping("/api/seller/shipments/{id}/label") public List<LabelService.LabelView> labels(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.labels(u, id); }
    @PostMapping("/api/seller/shipments/{id}/label/cancel") public LabelService.LabelView cancel(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody CancelBody b) { return svc.cancel(u, id, b.reason()); }
    @GetMapping("/api/seller/shipments/{id}/label/download") public ResponseEntity<byte[]> download(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) {
        LabelService.Download d = svc.download(u, id);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(d.filename()).build().toString()).header("X-Content-Type-Options", "nosniff").body(d.bytes());
    }
    @GetMapping("/api/seller/shipments/rate-quote") public LabelService.Quote quote(@RequestParam @Pattern(regexp = "^[A-Za-z0-9_-]{2,20}$") String carrier, @RequestParam @Min(1) @Max(50000) int weightGrams, @RequestParam(required = false) String state) { return svc.quote(carrier, weightGrams, state); }

    @GetMapping("/api/admin/shipments/{id}/label") public List<LabelService.LabelView> adminLabels(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.adminLabels(u, id); }
    @GetMapping("/api/admin/shipments/rate-rules") public List<LabelService.RateRule> rules(@AuthenticationPrincipal AuthUser u) { return svc.rules(u); }
    @PostMapping("/api/admin/shipments/rate-rules") @ResponseStatus(HttpStatus.CREATED) public LabelService.RateRule createRule(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody RuleBody b) { return svc.createRule(u, b.carrier(), b.destinationState(), b.weightMinGrams(), b.weightMaxGrams(), b.baseRate()); }
    @PutMapping("/api/admin/shipments/rate-rules/{id}") public LabelService.RateRule setRuleStatus(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody RuleStatus b) { return svc.setRuleStatus(u, id, b.status()); }
}
