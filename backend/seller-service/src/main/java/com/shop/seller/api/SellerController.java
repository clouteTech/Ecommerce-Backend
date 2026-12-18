package com.shop.seller.api;

import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.seller.domain.Entities.SellerProfile;
import com.shop.seller.service.SellerService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class SellerController {
    public record ProfileBody(@NotBlank @Size(min = 2, max = 150) String businessName) {}
    public record BankBody(@NotBlank @Size(min = 2, max = 120) String accountHolder, @NotBlank @Size(min = 2, max = 100) String bankName,
                           @NotBlank @Pattern(regexp = "^[A-Za-z]{4}0[A-Za-z0-9]{6}$", message = "invalid IFSC") String ifsc,
                           @NotBlank @Pattern(regexp = "^[0-9]{9,18}$", message = "9-18 digits") String accountNumber) {}
    public record DecisionBody(@NotBlank @Pattern(regexp = "APPROVED|REJECTED|RESUBMIT") String decision, @Size(max = 300) String remarks, List<UUID> rejectedDocumentIds) {}
    public record ActiveBody(@NotNull Boolean active, @NotBlank @Size(min = 3, max = 300) String reason) {}

    private final SellerService svc;
    public SellerController(SellerService svc) { this.svc = svc; }

    static ResponseEntity<byte[]> download(SellerService.FileData f) {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(f.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(f.name()).build().toString())
                .header("X-Content-Type-Options", "nosniff").body(f.bytes());
    }

    // ---- seller ----
    @GetMapping("/api/seller/profile")
    public SellerService.KycView profile(@AuthenticationPrincipal AuthUser u) { return svc.kyc(svc.own(u)); }

    @PostMapping("/api/seller/profile") @ResponseStatus(HttpStatus.CREATED)
    public SellerProfile create(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody ProfileBody b) { return svc.createProfile(u, b.businessName()); }

    @PutMapping("/api/seller/profile")
    public SellerProfile rename(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody ProfileBody b) { return svc.rename(u, b.businessName()); }

    @PostMapping(value = "/api/seller/kyc/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE) @ResponseStatus(HttpStatus.CREATED)
    public SellerService.DocView upload(@AuthenticationPrincipal AuthUser u, @RequestParam String documentType, @RequestPart("file") MultipartFile file) throws IOException {
        if (file.isEmpty()) throw ApiException.badRequest("EMPTY_FILE", "The file is empty");
        return svc.uploadDocument(u, documentType, file.getOriginalFilename(), file.getBytes());
    }

    @DeleteMapping("/api/seller/kyc/documents/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteDoc(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { svc.deleteDocument(u, id); }

    @GetMapping("/api/seller/kyc/documents/{id}/file")
    public ResponseEntity<byte[]> file(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { return download(svc.ownFile(u, id)); }

    @PutMapping("/api/seller/bank-account")
    public SellerService.BankView bank(@AuthenticationPrincipal AuthUser u, @Valid @RequestBody BankBody b) { return svc.saveBank(u, b.accountHolder(), b.bankName(), b.ifsc(), b.accountNumber()); }

    @PostMapping("/api/seller/kyc/submit")
    public SellerProfile submit(@AuthenticationPrincipal AuthUser u) { return svc.submit(u); }

    // ---- admin / super admin ----
    @GetMapping("/api/admin/sellers")
    public Map<String, Object> list(@AuthenticationPrincipal AuthUser u, @RequestParam(required = false) String status, @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        svc.requireReviewer(u);
        var p = svc.list(status, q, page, size);
        return Map.of("items", p.getContent(), "page", p.getNumber(), "size", p.getSize(), "total", p.getTotalElements(), "totalPages", p.getTotalPages());
    }

    @GetMapping("/api/admin/sellers/stats") public Map<String, Object> stats(@AuthenticationPrincipal AuthUser u) { svc.requireReviewer(u); return svc.stats(); }
    @GetMapping("/api/admin/sellers/{id}") public Map<String, Object> detail(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id) { svc.requireReviewer(u); return svc.adminDetail(id); }

    @GetMapping("/api/admin/sellers/{id}/documents/{docId}/file")
    public ResponseEntity<byte[]> adminFile(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @PathVariable UUID docId) { svc.requireReviewer(u); return download(svc.adminFile(id, docId)); }

    @PostMapping("/api/admin/sellers/{id}/decision")
    public SellerProfile decide(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody DecisionBody b) { return svc.decide(u, id, b.decision(), b.remarks(), b.rejectedDocumentIds()); }

    @PostMapping("/api/admin/sellers/{id}/active")
    public SellerProfile active(@AuthenticationPrincipal AuthUser u, @PathVariable UUID id, @Valid @RequestBody ActiveBody b) { return svc.setActive(u, id, b.active(), b.reason()); }
}
