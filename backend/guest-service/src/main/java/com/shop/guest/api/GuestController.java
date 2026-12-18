package com.shop.guest.api;

import com.shop.common.security.AuthUser;
import com.shop.guest.service.GuestService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
public class GuestController {
    public record ActivityBody(@NotBlank @Size(max = 64) String sessionKey, @NotBlank @Pattern(regexp = "PAGE_VIEW|SEARCH|PRODUCT_VIEW|CATEGORY_VIEW|ADD_TO_CART") String type, @Size(max = 120) String reference, @Size(max = 200) String detail) {}
    public record ConvertBody(@NotBlank @Size(max = 64) String sessionKey) {}

    private final GuestService svc;
    public GuestController(GuestService svc) { this.svc = svc; }

    @PostMapping("/api/guest/sessions") @ResponseStatus(HttpStatus.CREATED) public Map<String, Object> create(@RequestHeader(value = "User-Agent", required = false) String ua) { return svc.create(ua); }
    @PostMapping("/api/guest/activity") @ResponseStatus(HttpStatus.NO_CONTENT) public void activity(@Valid @RequestBody ActivityBody b) { svc.log(b.sessionKey(), b.type(), b.reference(), b.detail()); }
    @PostMapping("/api/guest/sessions/convert") @ResponseStatus(HttpStatus.NO_CONTENT) public void convert(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody ConvertBody b) { svc.convert(u, b.sessionKey()); }
    @GetMapping("/api/admin/guest/stats") public Map<String, Object> stats(@AuthenticationPrincipal AuthUser u) { return svc.stats(u); }
}