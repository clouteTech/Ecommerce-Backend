package com.shop.seller.service;

import com.shop.common.crypto.AesGcm;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.seller.domain.Entities.*;
import com.shop.seller.domain.repo.*;
import jakarta.persistence.EntityManager;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

@Service
public class SellerService {
    public static final List<String> DOC_TYPES = List.of("PAN", "GST", "ADDRESS_PROOF");
    private static final Set<String> EDITABLE = Set.of("DRAFT", "RESUBMIT_REQUIRED");

    private final SellerProfileRepository sellers;
    private final KycDocumentRepository docs;
    private final BankAccountRepository banks;
    private final StatusHistoryRepository history;
    private final KycStorage storage;
    private final Downstream down;
    private final AesGcm aes;
    private final EntityManager em;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public SellerService(SellerProfileRepository sellers, KycDocumentRepository docs, BankAccountRepository banks, StatusHistoryRepository history, KycStorage storage,
                         Downstream down, AesGcm aes, EntityManager em, JdbcTemplate jdbc, TransactionTemplate tx) {
        this.sellers = sellers; this.docs = docs; this.banks = banks; this.history = history; this.storage = storage; this.down = down; this.aes = aes; this.em = em; this.jdbc = jdbc; this.tx = tx;
    }

    // ---- views (never expose object keys or full account numbers) ----
    public record DocView(UUID id, String documentType, String originalName, String status, java.time.Instant createdAt) {}
    public record BankView(UUID id, String accountHolder, String bankName, String ifsc, String accountMasked, String status) {}
    public record KycView(SellerProfile profile, List<DocView> documents, BankView bankAccount, List<StatusHistory> history, List<String> missing) {}
    public record FileData(byte[] bytes, String contentType, String name) {}

    DocView view(KycDocument d) { return new DocView(d.getId(), d.getDocumentType(), d.getOriginalName(), d.getStatus(), d.getCreatedAt()); }
    BankView bankView(BankAccount b) { return new BankView(b.getId(), b.getAccountHolder(), b.getBankName(), b.getIfsc(), "XXXXXX" + b.getAccountLast4(), b.getStatus()); }

    public KycView kyc(SellerProfile p) {
        List<DocView> d = docs.findBySellerIdOrderByCreatedAtAsc(p.getId()).stream().map(this::view).toList();
        BankView b = banks.findBySellerIdAndStatus(p.getId(), "ACTIVE").map(this::bankView).orElse(null);
        return new KycView(p, d, b, history.findBySellerIdOrderByCreatedAtDesc(p.getId()), missing(d, b));
    }

    List<String> missing(List<DocView> d, BankView b) {
        List<String> m = new ArrayList<>();
        for (String t : DOC_TYPES) if (d.stream().noneMatch(x -> x.documentType().equals(t))) m.add(t + " document");
        if (d.stream().anyMatch(x -> "REJECTED".equals(x.status()))) m.add("replacement for rejected document(s)");
        if (b == null) m.add("bank account");
        return m;
    }

    // ---- seller side ----
    public SellerProfile own(AuthUser u) {
        return sellers.findByUserId(u.userId()).orElseThrow(() -> ApiException.notFound("NO_SELLER_PROFILE", "Create your seller profile first"));
    }

    public SellerProfile createProfile(AuthUser u, String businessName) {
        down.require(u.userId(), u.userType(), "MANAGE_OWN_PROFILE", Map.of());
        if (sellers.findByUserId(u.userId()).isPresent()) throw ApiException.conflict("PROFILE_EXISTS", "You already have a seller profile");
        try {
            return tx.execute(s -> {
                SellerProfile p = new SellerProfile(); p.setId(UUID.randomUUID());
                p.setSellerCode(String.format("SELL%03d", ((Number) em.createNativeQuery("select nextval('seller_code_seq')").getSingleResult()).longValue()));
                p.setUserId(u.userId()); p.setBusinessName(businessName.trim());
                p = sellers.saveAndFlush(p);
                record(p.getId(), null, "DRAFT", "Profile created", u.userId());
                return p;
            });
        } catch (DataIntegrityViolationException e) { throw ApiException.conflict("PROFILE_EXISTS", "You already have a seller profile"); }
    }

    public SellerProfile rename(AuthUser u, String businessName) {
        down.require(u.userId(), u.userType(), "MANAGE_OWN_PROFILE", Map.of());
        SellerProfile p = own(u);
        p.setBusinessName(businessName.trim());
        return sellers.save(p);
    }

    private SellerProfile editable(AuthUser u) {
        down.require(u.userId(), u.userType(), "MANAGE_OWN_PROFILE", Map.of());
        SellerProfile p = own(u);
        if (!EDITABLE.contains(p.getStatus())) throw ApiException.conflict("NOT_EDITABLE", "KYC details cannot be changed while the seller is " + p.getStatus());
        return p;
    }

    public DocView uploadDocument(AuthUser u, String type, String filename, byte[] data) {
        if (!DOC_TYPES.contains(type)) throw ApiException.badRequest("INVALID_DOCUMENT_TYPE", "Document type must be one of " + DOC_TYPES);
        if (data.length == 0) throw ApiException.badRequest("EMPTY_FILE", "The file is empty");
        if (data.length > KycStorage.MAX_BYTES) throw ApiException.badRequest("FILE_TOO_LARGE", "Files can be at most 5 MB");
        SellerProfile p = editable(u);
        KycStorage.detectType(data); // validate before touching anything
        String key = "sellers/" + p.getId() + "/" + type + "/" + UUID.randomUUID();
        storage.put(key, data);
        String safeName = filename == null ? "document" : filename.replaceAll("[^A-Za-z0-9._ -]", "_");
        if (safeName.length() > 150) safeName = safeName.substring(safeName.length() - 150);
        final String name = safeName;
        String oldKey = docs.findBySellerIdAndDocumentType(p.getId(), type).map(KycDocument::getObjectKey).orElse(null);
        KycDocument saved;
        try {
            saved = tx.execute(s -> {
                docs.findBySellerIdAndDocumentType(p.getId(), type).ifPresent(old -> { docs.delete(old); docs.flush(); });
                KycDocument d = new KycDocument(); d.setId(UUID.randomUUID()); d.setSellerId(p.getId()); d.setDocumentType(type); d.setObjectKey(key); d.setOriginalName(name);
                return docs.saveAndFlush(d);
            });
        } catch (RuntimeException e) { storage.delete(key); throw e; }
        if (oldKey != null) storage.delete(oldKey);
        return view(saved);
    }

    public void deleteDocument(AuthUser u, UUID docId) {
        SellerProfile own = own(u);
        KycDocument d = docs.findById(docId).filter(x -> x.getSellerId().equals(own.getId())).orElseThrow(() -> ApiException.notFound("DOCUMENT_NOT_FOUND", "Document not found"));
        editable(u); // ownership first, so another seller's document id never reveals anything
        docs.delete(d); storage.delete(d.getObjectKey());
    }

    public FileData ownFile(AuthUser u, UUID docId) {
        SellerProfile p = own(u);
        return file(docs.findById(docId).filter(x -> x.getSellerId().equals(p.getId())).orElseThrow(() -> ApiException.notFound("DOCUMENT_NOT_FOUND", "Document not found")));
    }

    FileData file(KycDocument d) { byte[] b = storage.get(d.getObjectKey()); return new FileData(b, KycStorage.detectType(b), d.getOriginalName()); }

    public BankView saveBank(AuthUser u, String holder, String bankName, String ifsc, String number) {
        SellerProfile p = editable(u);
        BankAccount saved = tx.execute(s -> {
            banks.findBySellerIdAndStatus(p.getId(), "ACTIVE").ifPresent(old -> { old.setStatus("INACTIVE"); banks.saveAndFlush(old); });
            BankAccount b = new BankAccount(); b.setId(UUID.randomUUID()); b.setSellerId(p.getId()); b.setAccountHolder(holder.trim()); b.setBankName(bankName.trim());
            b.setIfsc(ifsc.toUpperCase()); b.setAccountNumberCiphertext(aes.encrypt(number)); b.setAccountLast4(number.substring(number.length() - 4));
            return banks.saveAndFlush(b);
        });
        return bankView(saved);
    }

    public SellerProfile submit(AuthUser u) {
        SellerProfile p = editable(u);
        KycView k = kyc(p);
        if (!k.missing().isEmpty()) throw ApiException.conflict("KYC_INCOMPLETE", "Still needed: " + String.join(", ", k.missing()));
        return transition(p.getId(), "UNDER_REVIEW", "KYC submitted for review", u.userId(), Set.of("DRAFT", "RESUBMIT_REQUIRED"));
    }

    // ---- admin side ----
    /** Staff reads expose seller business data and KYC documents, so they need the review permission. */
    public void requireReviewer(AuthUser u) { down.require(u.userId(), u.userType(), "APPROVE_SELLER_KYC", Map.of()); }

    public Page<SellerProfile> list(String status, String q, int page, int size) {
        return sellers.search(status == null ? "" : status, q == null ? "" : q.trim(), PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100), Sort.by("createdAt").descending()));
    }

    public SellerProfile get(UUID id) { return sellers.findById(id).orElseThrow(() -> ApiException.notFound("SELLER_NOT_FOUND", "Seller not found")); }

    public Map<String, Object> adminDetail(UUID id) {
        SellerProfile p = get(id);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kyc", kyc(p));
        try { var u = down.user(p.getUserId()); m.put("email", u.email()); m.put("username", u.username()); } catch (RuntimeException e) { m.put("email", null); }
        return m;
    }

    public FileData adminFile(UUID sellerId, UUID docId) {
        return file(docs.findById(docId).filter(x -> x.getSellerId().equals(sellerId)).orElseThrow(() -> ApiException.notFound("DOCUMENT_NOT_FOUND", "Document not found")));
    }

    public Map<String, Object> stats() {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String s : List.of("DRAFT", "UNDER_REVIEW", "APPROVED", "REJECTED", "RESUBMIT_REQUIRED", "SUSPENDED")) m.put(s.toLowerCase(), sellers.countByStatus(s));
        return m;
    }

    public SellerProfile decide(AuthUser admin, UUID sellerId, String decision, String remarks, List<UUID> rejectedDocs) {
        down.require(admin.userId(), admin.userType(), "APPROVE_SELLER_KYC", Map.of("target.sellerId", sellerId.toString()));
        SellerProfile p = get(sellerId);
        if (!"UNDER_REVIEW".equals(p.getStatus())) throw ApiException.conflict("NOT_UNDER_REVIEW", "Only sellers under review can be decided");
        if (!"APPROVED".equals(decision) && (remarks == null || remarks.trim().length() < 3)) throw ApiException.badRequest("REMARKS_REQUIRED", "Remarks are required when rejecting or asking for resubmission");
        if ("RESUBMIT".equals(decision) && (rejectedDocs == null || rejectedDocs.isEmpty())) throw ApiException.badRequest("DOCUMENTS_REQUIRED", "Select the document(s) that must be replaced");
        String target = switch (decision) {
            case "APPROVED" -> "APPROVED";
            case "REJECTED" -> "REJECTED";
            case "RESUBMIT" -> "RESUBMIT_REQUIRED";
            default -> throw ApiException.badRequest("INVALID_DECISION", "Unknown decision");
        };
        String reason = remarks == null || remarks.isBlank() ? "KYC approved" : remarks.trim();
        down.recordApproval(sellerId, admin.userId(), decision, remarks); // audit row in admin_management_db first; a failure leaves the seller untouched
        return tx.execute(s -> {
            if ("APPROVED".equals(decision)) docs.findBySellerIdOrderByCreatedAtAsc(sellerId).forEach(d -> { d.setStatus("VERIFIED"); docs.save(d); });
            if ("RESUBMIT".equals(decision)) {
                for (UUID did : rejectedDocs) {
                    KycDocument d = docs.findById(did).filter(x -> x.getSellerId().equals(sellerId)).orElseThrow(() -> ApiException.badRequest("DOCUMENT_NOT_FOUND", "A selected document does not belong to this seller"));
                    d.setStatus("REJECTED"); docs.save(d);
                }
            }
            return transition(sellerId, target, reason, admin.userId(), Set.of("UNDER_REVIEW"));
        });
    }

    public SellerProfile setActive(AuthUser admin, UUID sellerId, boolean active, String reason) {
        down.require(admin.userId(), admin.userType(), "APPROVE_SELLER_KYC", Map.of("target.sellerId", sellerId.toString()));
        SellerProfile p = get(sellerId);
        if (active && !"SUSPENDED".equals(p.getStatus())) throw ApiException.conflict("INVALID_TRANSITION", "Only suspended sellers can be reactivated");
        if (!active && !"APPROVED".equals(p.getStatus())) throw ApiException.conflict("INVALID_TRANSITION", "Only approved sellers can be suspended");
        return transition(sellerId, active ? "APPROVED" : "SUSPENDED", reason, admin.userId(), Set.of(active ? "SUSPENDED" : "APPROVED"));
    }

    // ---- helpers ----
    private SellerProfile transition(UUID id, String to, String reason, UUID by, Set<String> allowedFrom) {
        return tx.execute(s -> {
            SellerProfile p = sellers.findById(id).orElseThrow();
            if (!allowedFrom.contains(p.getStatus())) throw ApiException.conflict("INVALID_TRANSITION", "Cannot move from " + p.getStatus() + " to " + to);
            String from = p.getStatus(); p.setStatus(to); p = sellers.saveAndFlush(p);
            record(id, from, to, reason, by);
            jdbc.update("insert into outbox_events (aggregate_id, event_type, payload) values (?, ?, ?::jsonb)", id, "SellerStatusChanged",
                    "{\"sellerId\":\"" + id + "\",\"status\":\"" + to + "\",\"userId\":\"" + p.getUserId() + "\",\"sellerCode\":\"" + p.getSellerCode() + "\"}");
            return p;
        });
    }

    public void record(UUID sellerId, String from, String to, String reason, UUID by) {
        StatusHistory h = new StatusHistory(); h.setId(UUID.randomUUID()); h.setSellerId(sellerId); h.setFromStatus(from); h.setToStatus(to); h.setReason(reason); h.setChangedBy(by);
        history.save(h);
    }
}
