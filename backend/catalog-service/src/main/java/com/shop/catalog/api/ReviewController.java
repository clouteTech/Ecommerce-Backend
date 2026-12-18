package com.shop.catalog.api;

import com.shop.catalog.domain.Docs.Review;
import com.shop.catalog.service.ReviewService;
import com.shop.common.security.AuthUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
public class ReviewController {
    public record WriteBody(@NotBlank String productId, @Min(1) @Max(5) int rating, @Size(max = 1000) String comment) {}
    public record ReportBody(@NotBlank @Size(min = 3, max = 200) String reason) {}
    public record DecisionBody(boolean approve, @Size(max = 300) String note) {}

    private final ReviewService svc;
    public ReviewController(ReviewService svc) { this.svc = svc; }

    @GetMapping("/api/catalog/products/{id}/reviews") public ReviewService.PageResult<ReviewService.PublicReview> list(@PathVariable String id, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "10") int size, @RequestParam(defaultValue = "recent") String sort) { return svc.publicList(id, page, size, sort); }
    @GetMapping("/api/catalog/products/{id}/rating") public ReviewService.Summary summary(@PathVariable String id) { return svc.summary(id); }

    @PostMapping("/api/customer/reviews") @ResponseStatus(HttpStatus.CREATED) public Review write(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody WriteBody b) { return svc.write(u, b.productId(), b.rating(), b.comment()); }
    @GetMapping("/api/customer/reviews/eligibility") public Map<String, Boolean> eligibility(@AuthenticationPrincipal AuthUser u, @RequestParam String productId) { return svc.canReview(u, productId); }
    @GetMapping("/api/customer/reviews/mine") public java.util.Optional<Review> mine(@AuthenticationPrincipal AuthUser u, @RequestParam String productId) { return svc.mine(u, productId); }
    @PostMapping("/api/customer/reviews/{id}/report") @ResponseStatus(HttpStatus.NO_CONTENT) public void report(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @Valid @RequestBody ReportBody b) { svc.report(u, id, b.reason()); }

    @GetMapping("/api/admin/reviews") public ReviewService.PageResult<ReviewService.AdminRow> adminList(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String status, @RequestParam(defaultValue = "false") boolean reported, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "15") int size) { return svc.adminList(u, status, reported, page, size); }
    @GetMapping("/api/admin/reviews/stats") public Map<String, Long> stats(@AuthenticationPrincipal AuthUser u) { return svc.stats(u); }
    @PostMapping("/api/admin/reviews/{id}/decision") public Review decide(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @Valid @RequestBody DecisionBody b) { return svc.decide(u, id, b.approve(), b.note()); }
}
