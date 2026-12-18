package com.shop.analytics.api;

import com.shop.analytics.service.AnalyticsService;
import com.shop.common.security.AuthUser;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
public class AnalyticsController {
    private final AnalyticsService svc;
    public AnalyticsController(AnalyticsService svc) { this.svc = svc; }

    @GetMapping("/api/admin/analytics/overview") public Map<String, Object> overview(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String from, @RequestParam(required = false) String to) { return svc.overview(u, from, to); }
    @GetMapping("/api/admin/analytics/daily") public List<Map<String, Object>> daily(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String from, @RequestParam(required = false) String to) { return svc.daily(u, from, to); }
    @GetMapping("/api/admin/analytics/products") public List<Map<String, Object>> products(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String from, @RequestParam(required = false) String to, @RequestParam(defaultValue = "10") int limit) { return svc.products(u, from, to, limit); }
    @GetMapping("/api/admin/analytics/sellers") public List<Map<String, Object>> sellers(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String from, @RequestParam(required = false) String to) { return svc.sellers(u, from, to); }
    @GetMapping("/api/admin/analytics/customers") public Map<String, Object> customers(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String from, @RequestParam(required = false) String to, @RequestParam(defaultValue = "10") int limit) { return svc.customers(u, from, to, limit); }
    @GetMapping("/api/admin/analytics/daily.csv") public ResponseEntity<String> csv(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/csv")).header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("daily-metrics.csv").build().toString()).header("X-Content-Type-Options", "nosniff").body(svc.dailyCsv(u, from, to));
    }
    @PostMapping("/api/admin/analytics/refresh") public Map<String, String> refresh(@AuthenticationPrincipal AuthUser u) { svc.requireReports(u); svc.pullFacts(); return Map.of("status", "refreshed"); }

    @GetMapping("/api/seller/analytics/dashboard") public Map<String, Object> seller(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String from, @RequestParam(required = false) String to) { return svc.sellerDashboard(u, from, to); }
}
