package com.shop.returns.api;

import com.shop.common.security.AuthUser;
import com.shop.returns.service.PickupService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
public class PickupController {
    public record ScheduleBody(@NotNull LocalDate pickupDate, @NotBlank String timeSlot) {}
    public record StatusBody(@NotBlank @Pattern(regexp = "PICKED_UP|FAILED") String status, @Size(max = 200) String note) {}

    private final PickupService svc;
    public PickupController(PickupService svc) { this.svc = svc; }

    @GetMapping("/api/customer/returns/{id}/pickups") public List<PickupService.Pickup> mine(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.customerList(u, id); }
    @PostMapping("/api/customer/returns/{id}/pickups") @ResponseStatus(HttpStatus.CREATED) public PickupService.Pickup schedule(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody ScheduleBody b) { return svc.schedule(u, id, b.pickupDate(), b.timeSlot()); }
    @PutMapping("/api/customer/returns/{id}/pickups") public PickupService.Pickup reschedule(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody ScheduleBody b) { return svc.reschedule(u, id, b.pickupDate(), b.timeSlot()); }
    @PostMapping("/api/customer/returns/{id}/pickups/cancel") public PickupService.Pickup cancel(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.cancel(u, id); }

    @GetMapping("/api/seller/returns/{id}/pickups") public List<PickupService.Pickup> sellerList(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.staffList(u, id); }
    @PostMapping("/api/seller/returns/{id}/pickups/status") public PickupService.Pickup sellerStatus(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody StatusBody b) { return svc.update(u, id, b.status(), b.note()); }
    @GetMapping("/api/admin/returns/{id}/pickups") public List<PickupService.Pickup> adminList(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return svc.staffList(u, id); }
    @PostMapping("/api/admin/returns/{id}/pickups/status") public PickupService.Pickup adminStatus(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody StatusBody b) { return svc.update(u, id, b.status(), b.note()); }
}
