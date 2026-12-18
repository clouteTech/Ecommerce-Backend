package com.shop.seller.config;

import com.shop.common.crypto.AesGcm;
import com.shop.seller.domain.Entities.*;
import com.shop.seller.domain.repo.*;
import com.shop.seller.service.KycStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Sample sellers from the approved data set: SELL001 (USER003, approved) and SELL002 (USER006, awaiting review). Idempotent. */
@Component
public class SampleDataSeeder implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(SampleDataSeeder.class);
    private static final UUID SYSTEM = new UUID(0, 0);
    private static final UUID ADMIN_USER = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private final SellerProfileRepository sellers; private final KycDocumentRepository docs; private final BankAccountRepository banks;
    private final StatusHistoryRepository history; private final KycStorage storage; private final AesGcm aes; private final AppProps props;

    public SampleDataSeeder(SellerProfileRepository sellers, KycDocumentRepository docs, BankAccountRepository banks, StatusHistoryRepository history, KycStorage storage, AesGcm aes, AppProps props) {
        this.sellers = sellers; this.docs = docs; this.banks = banks; this.history = history; this.storage = storage; this.aes = aes; this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!props.seedEnabled()) return;
        try {
            seed(1, "SELL001", 3, "ABC Electronics Pvt Ltd", "APPROVED", "HDFC Bank", "HDFC0001234", "50100234567890");
            seed(2, "SELL002", 6, "Metro Digital Traders", "UNDER_REVIEW", "ICICI Bank", "ICIC0004321", "123456789012");
        } catch (Exception e) { log.error("Seller sample data could not be created: {}", e.getMessage()); }
    }

    private static byte[] pdf(String text) { return ("%PDF-1.4\n1 0 obj<</Type/Catalog>>endobj\n% " + text + "\ntrailer<</Root 1 0 R>>\n%%EOF\n").getBytes(StandardCharsets.UTF_8); }

    private void seed(int n, String code, int userNo, String name, String status, String bank, String ifsc, String account) {
        UUID id = UUID.fromString(String.format("00000000-0000-0000-0011-%012d", n));
        if (sellers.existsById(id)) return;
        SellerProfile p = new SellerProfile(); p.setId(id); p.setSellerCode(code); p.setUserId(UUID.fromString(String.format("00000000-0000-0000-0000-%012d", userNo)));
        p.setBusinessName(name); p.setStatus(status); sellers.save(p);
        for (String t : new String[]{"PAN", "GST", "ADDRESS_PROOF"}) {
            String key = "sellers/" + id + "/" + t + "/seed";
            storage.put(key, pdf(code + " " + t + " sample document"));
            KycDocument d = new KycDocument(); d.setId(UUID.randomUUID()); d.setSellerId(id); d.setDocumentType(t); d.setObjectKey(key); d.setOriginalName(code.toLowerCase() + "-" + t.toLowerCase() + ".pdf");
            d.setStatus("APPROVED".equals(status) ? "VERIFIED" : "PENDING"); docs.save(d);
        }
        BankAccount b = new BankAccount(); b.setId(UUID.randomUUID()); b.setSellerId(id); b.setAccountHolder(name); b.setBankName(bank); b.setIfsc(ifsc);
        b.setAccountNumberCiphertext(aes.encrypt(account)); b.setAccountLast4(account.substring(account.length() - 4)); banks.save(b);
        hist(id, null, "DRAFT", "Profile created", SYSTEM);
        hist(id, "DRAFT", "UNDER_REVIEW", "KYC submitted for review", p.getUserId());
        if ("APPROVED".equals(status)) hist(id, "UNDER_REVIEW", "APPROVED", "KYC approved", ADMIN_USER);
        log.info("Seeded seller {}", code);
    }

    private void hist(UUID id, String from, String to, String reason, UUID by) {
        StatusHistory h = new StatusHistory(); h.setId(UUID.randomUUID()); h.setSellerId(id); h.setFromStatus(from); h.setToStatus(to); h.setReason(reason); h.setChangedBy(by); history.save(h);
    }
}
