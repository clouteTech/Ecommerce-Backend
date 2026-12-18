package com.shop.config.api;

import com.shop.common.security.AuthUser;
import com.shop.config.service.ConfigService;
import com.shop.config.service.HealthService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class ConfigController {
    public record ValueBody(@NotBlank @Size(max = 500) String value, @Size(max = 300) String reason) {}
    public record FlagBody(boolean enabled, @Min(0) @Max(100) int rolloutPercent) {}
    public record NewFlag(@NotBlank @Pattern(regexp = "^[a-z][a-z0-9_]{2,59}$", message = "lower-case letters, digits and _") String key, @NotBlank @Size(min = 3, max = 200) String description, boolean enabled) {}
    public record Decision(boolean approve, @Size(max = 300) String note) {}

    private final ConfigService svc; private final HealthService health;
    public ConfigController(ConfigService svc, HealthService health) { this.svc = svc; this.health = health; }

    @GetMapping("/api/config/public") public Map<String, Object> pub(@RequestParam(required = false) String subject) { return svc.publicView(subject); }

    @GetMapping("/api/admin/config/settings") public List<Map<String, Object>> settings(@AuthenticationPrincipal AuthUser u) { return svc.settings(u); }
    @PutMapping("/api/admin/config/settings/{key}") public Map<String, Object> setSetting(@AuthenticationPrincipal AuthUser u, @PathVariable String key, @Valid @RequestBody ValueBody b) { return svc.setSetting(u, key, b.value()); }
    @GetMapping("/api/admin/config/system") public List<Map<String, Object>> system(@AuthenticationPrincipal AuthUser u) { return svc.system(u); }
    @PutMapping("/api/admin/config/system/{key}") public Map<String, Object> changeSystem(@AuthenticationPrincipal AuthUser u, @PathVariable String key, @Valid @RequestBody ValueBody b) { return svc.changeSystem(u, key, b.value(), b.reason()); }
    @GetMapping("/api/admin/config/security") public List<Map<String, Object>> security(@AuthenticationPrincipal AuthUser u) { return svc.security(u); }
    @PutMapping("/api/admin/config/security/{key}") public Map<String, Object> changeSecurity(@AuthenticationPrincipal AuthUser u, @PathVariable String key, @Valid @RequestBody ValueBody b) { return svc.changeSecurity(u, key, b.value(), b.reason()); }
    @GetMapping("/api/admin/config/flags") public List<Map<String, Object>> flags(@AuthenticationPrincipal AuthUser u) { return svc.flags(u); }
    @PostMapping("/api/admin/config/flags") @ResponseStatus(HttpStatus.CREATED) public Map<String, Object> createFlag(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody NewFlag b) { return svc.createFlag(u, b.key(), b.description(), b.enabled()); }
    @PutMapping("/api/admin/config/flags/{key}") public Map<String, Object> setFlag(@AuthenticationPrincipal AuthUser u, @PathVariable String key, @Valid @RequestBody FlagBody b) { return svc.setFlag(u, key, b.enabled(), b.rolloutPercent()); }
    @GetMapping("/api/admin/config/requests") public List<Map<String, Object>> requests(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String status) { return svc.requests(u, status); }
    @PostMapping("/api/admin/config/requests/{id}/decision") public Map<String, Object> decide(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody Decision b) { return svc.decide(u, id, b.approve(), b.note()); }
    @GetMapping("/api/admin/config/health") public List<Map<String, Object>> health(@AuthenticationPrincipal AuthUser u) { return health.check(u); }

    // internal: other services read live values
    @GetMapping("/api/internal/config/{key}") public Map<String, String> value(@PathVariable String key) { return svc.value(key).map(v -> Map.of("key", key, "value", v)).orElse(Map.of("key", key)); }
    @GetMapping("/api/internal/config/flags/{key}") public Map<String, Object> flag(@PathVariable String key, @RequestParam(required = false) String subject) { return Map.of("key", key, "enabled", svc.flag(key, subject).orElse(false), "known", svc.flag(key, subject).isPresent()); }
}