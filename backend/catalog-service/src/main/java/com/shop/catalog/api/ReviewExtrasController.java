package com.shop.catalog.api;

import com.shop.catalog.domain.Docs.ReviewModeration;
import com.shop.catalog.service.ReviewExtrasService;
import com.shop.common.security.AuthUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@RestController
public class ReviewExtrasController {
    public record VoteBody(@NotNull Boolean helpful) {}
    private final ReviewExtrasService svc;
    public ReviewExtrasController(ReviewExtrasService svc) { this.svc = svc; }

    private static ResponseEntity<byte[]> image(ReviewExtrasService.ImageFile f, boolean cache) {
        var b = ResponseEntity.ok().contentType(MediaType.parseMediaType(f.contentType())).header("X-Content-Type-Options", "nosniff");
        return (cache ? b.cacheControl(CacheControl.maxAge(5, TimeUnit.MINUTES).cachePublic()) : b.cacheControl(CacheControl.noStore())).body(f.bytes());
    }

    // votes (customers only)
    @PutMapping("/api/customer/reviews/{id}/vote") public ReviewExtrasService.VoteResult vote(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @Valid @RequestBody VoteBody b) { return svc.vote(u, id, b.helpful()); }
    @DeleteMapping("/api/customer/reviews/{id}/vote") public ReviewExtrasService.VoteResult withdraw(@AuthenticationPrincipal AuthUser u, @PathVariable String id) { return svc.withdraw(u, id); }
    @GetMapping("/api/customer/reviews/votes") public Map<String, Boolean> myVotes(@AuthenticationPrincipal AuthUser u, @RequestParam String productId) { return svc.myVotes(u, productId); }

    // photos
    @GetMapping("/api/customer/reviews/{id}/images") public List<ReviewExtrasService.ImageView> myImages(@AuthenticationPrincipal AuthUser u, @PathVariable String id) { return svc.myImages(u, id); }
    @PostMapping("/api/customer/reviews/{id}/images") @ResponseStatus(HttpStatus.CREATED) public ReviewExtrasService.ImageView add(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @RequestPart("file") MultipartFile file) throws IOException { return svc.addImage(u, id, file); }
    @DeleteMapping("/api/customer/reviews/{id}/images/{imageId}") @ResponseStatus(HttpStatus.NO_CONTENT) public void remove(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @PathVariable String imageId) { svc.deleteImage(u, id, imageId); }
    @GetMapping("/api/catalog/reviews/{id}/images/{imageId}/file") public ResponseEntity<byte[]> publicImage(@PathVariable String id, @PathVariable String imageId) { return image(svc.publicFile(id, imageId), true); }
    @GetMapping("/api/customer/reviews/{id}/images/{imageId}/file") public ResponseEntity<byte[]> ownImage(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @PathVariable String imageId) { return image(svc.ownFile(u, id, imageId), false); }
    @GetMapping("/api/admin/reviews/{id}/images") public List<ReviewExtrasService.ImageView> adminImages(@AuthenticationPrincipal AuthUser u, @PathVariable String id) { return svc.moderatorImages(u, id); }
    @GetMapping("/api/admin/reviews/{id}/images/{imageId}/file") public ResponseEntity<byte[]> adminImage(@AuthenticationPrincipal AuthUser u, @PathVariable String id, @PathVariable String imageId) { return image(svc.moderatorFile(u, id, imageId), false); }

    // moderation trail
    @GetMapping("/api/admin/reviews/{id}/history") public List<ReviewModeration> history(@AuthenticationPrincipal AuthUser u, @PathVariable String id) { return svc.history(u, id); }
}
