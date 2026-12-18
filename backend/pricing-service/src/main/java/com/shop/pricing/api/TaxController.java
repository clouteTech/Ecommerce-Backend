package com.shop.pricing.api;

import com.shop.common.security.AuthUser;
import com.shop.pricing.service.TaxService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController @org.springframework.validation.annotation.Validated
public class TaxController {
    public record RateBody(@NotBlank @Pattern(regexp = "^[A-Za-z]{2}$") String country, @Size(max = 60) String state, @NotBlank @Pattern(regexp = "^[A-Za-z][A-Za-z0-9_]{1,29}$") String taxClass,
                           @NotNull @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 2) BigDecimal ratePercent, @NotNull LocalDate validFrom, LocalDate validTo, @Size(max = 200) String reason) {}
    public record UpdateBody(LocalDate validTo, @Pattern(regexp = "ACTIVE|INACTIVE") String status, @NotBlank @Size(min = 3, max = 200) String reason) {}
    public record LineBody(@NotBlank String taxClass, @NotNull @DecimalMin("0") BigDecimal amount) {}
    public record QuoteBody(@Size(max = 2) String country, @NotBlank @Size(max = 60) String state, @NotEmpty @Size(max = 200) List<@Valid LineBody> lines) {}

    private final TaxService svc;
    public TaxController(TaxService svc) { this.svc = svc; }

    @GetMapping("/api/admin/pricing/tax-rates") public List<TaxService.Rate> list(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String taxClass, @RequestParam(required = false) String state, @RequestParam(required = false) String status) { return svc.list(u, taxClass, state, status); }
    @PostMapping("/api/admin/pricing/tax-rates") @ResponseStatus(HttpStatus.CREATED) public TaxService.Rate create(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody RateBody b) { return svc.create(u, b.country(), b.state(), b.taxClass(), b.ratePercent(), b.validFrom(), b.validTo(), b.reason()); }
    @PutMapping("/api/admin/pricing/tax-rates/{id}") public TaxService.Rate update(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody UpdateBody b) { return svc.update(u, id, b.validTo(), b.status(), b.reason()); }
    @GetMapping("/api/admin/pricing/tax-rates/{id}/history") public List<TaxService.History> history(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.history(u, id); }
    @PostMapping("/api/admin/pricing/tax-quote") public TaxService.Quote adminQuote(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody QuoteBody b) {
        return svc.quote(b.country(), b.state(), b.lines().stream().map(l -> new TaxService.Line(l.taxClass(), l.amount())).toList());
    }

    @GetMapping("/api/internal/pricing/tax/rates") public Map<String, BigDecimal> rates(@RequestParam(defaultValue = "IN") String country, @RequestParam(required = false) String state, @RequestParam String classes) { return svc.rates(country, state, List.of(classes.split(","))); }
    @GetMapping("/api/internal/pricing/tax/classes") public List<String> classes() { return svc.classes(); }
    @PostMapping("/api/internal/pricing/tax/quote") public TaxService.Quote quote(@Valid @RequestBody QuoteBody b) { return svc.quote(b.country(), b.state(), b.lines().stream().map(l -> new TaxService.Line(l.taxClass(), l.amount())).toList()); }
}
