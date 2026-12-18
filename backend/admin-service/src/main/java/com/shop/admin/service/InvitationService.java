package com.shop.admin.service;

import com.shop.admin.domain.Entities.*;
import com.shop.admin.domain.repo.*;
import com.shop.common.web.ApiException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Map;

/** Public, token-based onboarding of an invited admin: validate -> set password + start TOTP -> confirm first code. */
@Service
public class InvitationService {
    private final InvitationRepository invitations;
    private final AdminProfileRepository profiles;
    private final StatusHistoryRepository history;
    private final Downstream down;
    private final AdminService admins;
    private final TransactionTemplate tx;

    public InvitationService(InvitationRepository invitations, AdminProfileRepository profiles, StatusHistoryRepository history, Downstream down, AdminService admins, TransactionTemplate tx) {
        this.invitations = invitations; this.profiles = profiles; this.history = history; this.down = down; this.admins = admins; this.tx = tx;
    }

    private Invitation valid(String token) {
        Invitation i = invitations.findByTokenHash(AdminService.sha256(token)).orElseThrow(() -> ApiException.notFound("INVITATION_INVALID", "This invitation link is not valid"));
        if (!"PENDING".equals(i.getStatus())) throw ApiException.conflict("INVITATION_USED", "This invitation is no longer active");
        if (i.getExpiresAt().isBefore(Instant.now())) {
            i.setStatus("EXPIRED"); invitations.save(i);
            throw new ApiException(org.springframework.http.HttpStatus.GONE, "INVITATION_EXPIRED", "This invitation has expired. Ask a Super Admin to resend it.");
        }
        return i;
    }

    public Map<String, Object> validate(String token) {
        Invitation i = valid(token);
        AdminProfile p = profiles.findById(i.getAdminId()).orElseThrow();
        Downstream.UserInfo u = down.user(p.getUserId());
        return Map.of("adminCode", p.getAdminCode(), "fullName", p.getFullName(), "email", u.email(), "expiresAt", i.getExpiresAt());
    }

    /** Stores the password and returns a fresh TOTP secret (repeatable until the first code is confirmed). */
    public Downstream.MfaSetup accept(String token, String password) {
        Invitation i = valid(token);
        AdminProfile p = profiles.findById(i.getAdminId()).orElseThrow();
        down.setPassword(p.getUserId(), password);
        return down.mfaSetup(p.getUserId());
    }

    public void confirm(String token, String code) {
        Invitation i = valid(token);
        AdminProfile p = profiles.findById(i.getAdminId()).orElseThrow();
        down.mfaConfirm(p.getUserId(), code); // identity activates the account only when the code is right
        tx.executeWithoutResult(s -> {
            Invitation x = invitations.findById(i.getId()).orElseThrow();
            x.setStatus("ACCEPTED"); x.setAcceptedAt(Instant.now()); invitations.save(x);
            AdminProfile a = profiles.findById(p.getId()).orElseThrow();
            String from = a.getStatus(); a.setStatus("ACTIVE"); profiles.save(a);
            admins.record(a.getId(), from, "ACTIVE", "Invitation accepted", a.getId());
            admins.outbox(a.getId(), "AdminActivated", "{\"adminId\":\"" + a.getId() + "\"}");
        });
    }
}