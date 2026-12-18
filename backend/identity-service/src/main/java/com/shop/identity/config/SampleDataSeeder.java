package com.shop.identity.config;

import com.shop.common.crypto.AesGcm;
import com.shop.identity.domain.Entities.*;
import com.shop.identity.domain.repo.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Creates the approved sample accounts (USER001..USER006) once, with fixed readable UUIDs so every
 * service can refer to the same people. Runs only when SEED_PASSWORD is set in .env.
 */
@Component
public class SampleDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SampleDataSeeder.class);

    public static UUID uid(int n) { return UUID.fromString(String.format("00000000-0000-0000-0000-%012d", n)); }

    private record Seed(int n, String username, String email, String phone, String type) {}

    private static final Seed[] SEEDS = {
            new Seed(1, "superadmin", "superadmin@shop.com", null, "SUPER_ADMIN"),
            new Seed(2, "admin01", "admin@shop.com", "+919800000002", "ADMIN"),
            new Seed(3, "abc_electronics", "seller@abc.example", "+919800000003", "SELLER"),
            new Seed(4, "rahul_k", "rahul@mail.example", "+919800000004", "CUSTOMER"),
            new Seed(5, "priya_n", "priya@mail.example", "+919800000005", "CUSTOMER"),
            new Seed(6, "metro_digital", "seller2@metro.example", "+919800000006", "SELLER"),
    };

    private final UserRepository users;
    private final CredentialRepository creds;
    private final MfaSettingsRepository mfa;
    private final PasswordEncoder encoder;
    private final AesGcm aes;
    private final AppProps props;

    public SampleDataSeeder(UserRepository users, CredentialRepository creds, MfaSettingsRepository mfa,
                            PasswordEncoder encoder, AesGcm aes, AppProps props) {
        this.users = users; this.creds = creds; this.mfa = mfa; this.encoder = encoder; this.aes = aes; this.props = props;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        String pw = props.seed().password();
        if (pw == null || pw.isBlank()) { log.info("SEED_PASSWORD not set: skipping sample accounts"); return; }
        String totp = props.seed().totpSecret();
        for (Seed s : SEEDS) {
            if (users.existsById(uid(s.n()))) continue;
            User u = new User(uid(s.n()));
            u.setUsername(s.username()); u.setEmail(s.email()); u.setPhone(s.phone());
            u.setUserType(s.type()); u.setStatus("ACTIVE");
            users.save(u);
            creds.save(new Credential(u.getId(), encoder.encode(pw)));
            if (("SUPER_ADMIN".equals(s.type()) || "ADMIN".equals(s.type())) && totp != null && !totp.isBlank()) {
                MfaSettings m = new MfaSettings(u.getId());
                m.setSecretCiphertext(aes.encrypt(totp));
                m.setEnabled(true);
                mfa.save(m);
            }
            log.info("Seeded sample account {} ({})", s.username(), s.type());
        }
    }
}

