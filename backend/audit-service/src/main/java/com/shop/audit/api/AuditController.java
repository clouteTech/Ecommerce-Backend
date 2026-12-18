package com.shop.audit.api;

import com.shop.audit.service.AuditService;
import com.shop.common.security.AuthUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/admin/audit")
public class AuditController {
    private final AuditService svc;
    public AuditController(AuditService svc) { this.svc = svc; }

    @GetMapping("/logs") public AuditService.PageResult logs(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String source, @RequestParam(required = false) String type, @RequestParam(required = false) String q, @RequestParam(required = false) String from, @RequestParam(required = false) String to, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) { return svc.logs(u, source, type, q, from, to, page, size); }
    @GetMapping("/admin-activity") public AuditService.PageResult admin(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String admin, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) { return svc.adminActivity(u, admin, page, size); }
    @GetMapping("/security") public AuditService.PageResult security(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String severity, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) { return svc.security(u, severity, page, size); }
    @GetMapping("/config-changes") public AuditService.PageResult config(@AuthenticationPrincipal AuthUser u, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) { return svc.configChanges(u, page, size); }
    @GetMapping("/stats") public Map<String, Object> stats(@AuthenticationPrincipal AuthUser u) { return svc.stats(u); }
}