package com.shop.shipping.delivery.api;

import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.shipping.delivery.api.dto.DeliveryDtos.*;
import com.shop.shipping.delivery.service.DeliveryConfigService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

/** Delivery configuration for platform administrators: reads need VIEW_ORDERS, changes need MANAGE_PLATFORM_CONFIG. */
@RestController
@RequestMapping("/api/admin/shipping")
public class AdminDeliveryController {
    private final DeliveryConfigService svc;
    public AdminDeliveryController(DeliveryConfigService svc) { this.svc = svc; }

    @GetMapping("/delivery-rules") public List<RuleView> rules(@AuthenticationPrincipal AuthUser u) { return svc.rules(u); }
    @PutMapping("/delivery-rules/{method}") public List<RuleView> replaceRules(@AuthenticationPrincipal AuthUser u, @PathVariable String method, @Valid @RequestBody RulesReplaceRequest b) { return svc.replaceRules(u, method.toUpperCase(), b); }

    @GetMapping("/holidays") public List<HolidayView> holidays(@AuthenticationPrincipal AuthUser u) { return svc.holidays(u); }
    @PostMapping("/holidays") @ResponseStatus(HttpStatus.CREATED) public HolidayView addHoliday(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody HolidayRequest b) { return svc.addHoliday(u, b); }
    @DeleteMapping("/holidays/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) public void removeHoliday(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { svc.removeHoliday(u, id); }

    @GetMapping("/serviceability") public List<ServiceabilityRuleView> serviceability(@AuthenticationPrincipal AuthUser u) { return svc.serviceability(u); }
    @PutMapping("/serviceability/{prefix}") public ServiceabilityRuleView upsertServiceability(@AuthenticationPrincipal AuthUser u, @PathVariable String prefix, @Valid @RequestBody ServiceabilityRuleRequest b) { return svc.upsertServiceability(u, prefix, b); }

    /** India Post All-India Pincode Directory CSV (data.gov.in). */
    @PostMapping(value = "/pincodes/import", consumes = "multipart/form-data")
    public PincodeImportResult importPincodes(@AuthenticationPrincipal AuthUser u, @RequestParam("file") MultipartFile file) {
        if (file.isEmpty()) throw ApiException.badRequest("CSV_EMPTY", "Choose the pincode directory CSV file");
        try { return svc.importIndiaPostDirectory(u, file.getInputStream()); } catch (IOException e) { throw ApiException.badRequest("CSV_UNREADABLE", "The file could not be read"); }
    }
}
