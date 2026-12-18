package com.shop.admin.service;

import com.shop.admin.config.AppProps;
import com.shop.admin.domain.Entities.*;
import com.shop.admin.domain.repo.*;
import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import jakarta.persistence.EntityManager;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Admin lifecycle. Creation is a saga across Admin, Identity and Authorization services; each step is committed and recorded in
 * admin_operations so a retry with the same Idempotency-Key resumes where it stopped instead of duplicating anything.
 */
@Service
public class AdminService {
    static final List<String> STEPS = List.of("STARTED", "PROFILE_CREATED", "IDENTITY_CREATED", "ROLE_ASSIGNED", "INVITATION_SENT");
    static final Set<String> SCOPE_TYPES = Set.of("CATEGORY", "SELLER", "REGION");
    private static final SecureRandom RNG = new SecureRandom();

    private final AdminProfileRepository profiles;
    private final InvitationRepository invitations;
    private final StatusHistoryRepository history;
    private final AssignmentRepository assignments;
    private final OperationRepository operations;
    private final Downstream down;
    private final MailService mail;
    private final AppProps props;
    private final EntityManager em;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public AdminService(AdminProfileRepository profiles, InvitationRepository invitations, StatusHistoryRepository history, AssignmentRepository assignments,
                        OperationRepository operations, Downstream down, MailService mail, AppProps props, EntityManager em, JdbcTemplate jdbc, TransactionTemplate tx) {
        this.profiles = profiles; this.invitations = invitations; this.history = history; this.assignments = assignments; this.operations = operations;
        this.down = down; this.mail = mail; this.props = props; this.em = em; this.jdbc = jdbc; this.tx = tx;
    }

    public record CreateAdminRequest(String fullName, String username, String email, String phone) {}

    public static String sha256(String s) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    public static String newToken() { byte[] b = new byte[32]; RNG.nextBytes(b); return Base64.getUrlEncoder().withoutPadding().encodeToString(b); }

    public AdminProfile actor(AuthUser u) {
        return profiles.findByUserIdAndDeletedAtIsNull(u.userId()).orElseThrow(() -> ApiException.forbidden("NO_ADMIN_PROFILE", "No administrator profile exists for this account"));
    }

    // ---- creation saga -------------------------------------------------------------------------------------------------------

    public AdminProfile create(AuthUser caller, CreateAdminRequest r, String key) {
        down.requirePermission(caller.userId(), caller.userType(), "CREATE_ADMIN");
        AdminProfile creator = actor(caller);

        Operation op = operations.findByIdempotencyKey(key).orElse(null);
        if (op == null) {
            op = new Operation(); op.setId(UUID.randomUUID()); op.setIdempotencyKey(key); op.setOperation("CREATE_ADMIN"); op.setStep("STARTED"); op.setState("IN_PROGRESS");
            try { op = operations.saveAndFlush(op); }
            catch (DataIntegrityViolationException e) { throw ApiException.conflict("OPERATION_IN_PROGRESS", "The same request is already being processed"); }
        } else if ("COMPLETED".equals(op.getState())) {
            return profiles.findById(op.getAdminId()).orElseThrow();
        } else {
            op.setRetryCount(op.getRetryCount() + 1); op.setState("IN_PROGRESS"); op = operations.save(op);
        }

        try {
            int done = STEPS.indexOf(op.getStep());
            AdminProfile p = op.getAdminId() == null ? null : profiles.findById(op.getAdminId()).orElse(null);
            if (done < 1) {
                p = tx.execute(s -> {
                    AdminProfile n = new AdminProfile();
                    n.setId(UUID.randomUUID());
                    Number seq = (Number) em.createNativeQuery("select nextval('admin_code_seq')").getSingleResult();
                    n.setAdminCode(String.format("ADMIN%03d", seq.longValue()));
                    n.setFullName(r.fullName().trim()); n.setStatus("PENDING"); n.setCreatedByAdminId(creator.getId());
                    return profiles.save(n);
                });
                op = progress(op, "PROFILE_CREATED", p.getId());
            }
            if (done < 2) {
                Downstream.UserRef ref = down.createAdminUser(r.username().trim(), r.email().trim(), r.phone());
                final UUID pid = p.getId();
                p = tx.execute(s -> { AdminProfile x = profiles.findById(pid).orElseThrow(); x.setUserId(ref.userId()); return profiles.save(x); });
                op = progress(op, "IDENTITY_CREATED", p.getId());
            }
            if (done < 3) {
                down.assignRole(p.getUserId(), "ADMIN", caller.userId());
                op = progress(op, "ROLE_ASSIGNED", p.getId());
            }
            if (done < 4) {
                final AdminProfile fp = p;
                sendInvitation(fp, r.email().trim());
                final UUID pid = p.getId();
                p = tx.execute(s -> {
                    AdminProfile x = profiles.findById(pid).orElseThrow();
                    x.setStatus("INVITED"); x = profiles.save(x);
                    record(x.getId(), "PENDING", "INVITED", "Invitation sent", creator.getId());
                    outbox(x.getId(), "AdminInvited", "{\"adminId\":\"" + x.getId() + "\",\"adminCode\":\"" + x.getAdminCode() + "\"}");
                    return x;
                });
                op = progress(op, "INVITATION_SENT", p.getId());
            }
            op.setState("COMPLETED"); operations.save(op);
            return p;
        } catch (RuntimeException e) {
            Operation failed = operations.findByIdempotencyKey(key).orElse(op);
            failed.setState("FAILED"); operations.save(failed);
            throw e;
        }
    }

    private Operation progress(Operation op, String step, UUID adminId) {
        op.setStep(step); op.setAdminId(adminId); return operations.save(op);
    }

    /** Revokes any pending invitation, creates a new one and emails it. */
    private void sendInvitation(AdminProfile p, String email) {
        String token = newToken();
        tx.executeWithoutResult(s -> {
            invitations.findByAdminIdAndStatus(p.getId(), "PENDING").ifPresent(old -> { old.setStatus("REVOKED"); invitations.saveAndFlush(old); });
            Invitation i = new Invitation(); i.setId(UUID.randomUUID()); i.setAdminId(p.getId()); i.setTokenHash(sha256(token));
            i.setExpiresAt(Instant.now().plus(props.invitationTtlHours(), ChronoUnit.HOURS));
            invitations.save(i);
        });
        mail.sendInvitation(email, p.getFullName(), token);
    }

    public void resendInvitation(AuthUser caller, UUID adminId) {
        down.requirePermission(caller.userId(), caller.userType(), "MANAGE_ADMINS");
        AdminProfile p = get(adminId);
        if (!"INVITED".equals(p.getStatus())) throw ApiException.conflict("NOT_INVITED", "Only admins who have not yet accepted can be re-invited");
        Downstream.UserInfo u = down.user(p.getUserId());
        sendInvitation(p, u.email());
    }

    // ---- queries ------------------------------------------------------------------------------------------------------------

    public Page<AdminProfile> list(String status, String q, int page, int size) {
        return profiles.search(status == null ? "" : status, q == null ? "" : q.trim(), PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100), Sort.by("createdAt").descending()));
    }

    public AdminProfile get(UUID id) {
        return profiles.findByIdAndDeletedAtIsNull(id).orElseThrow(() -> ApiException.notFound("ADMIN_NOT_FOUND", "Admin not found"));
    }

    public Map<String, Object> detail(UUID id) {
        AdminProfile p = get(id);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("profile", p);
        try { var u = down.user(p.getUserId()); m.put("email", u.email()); m.put("username", u.username()); } catch (RuntimeException e) { m.put("email", null); }
        m.put("assignments", assignments.findByAdminIdOrderByCreatedAtDesc(id));
        m.put("statusHistory", history.findByAdminIdOrderByCreatedAtDesc(id));
        m.put("invitations", invitations.findByAdminIdOrderByCreatedAtDesc(id).stream().map(i -> Map.of("id", i.getId(), "status", effective(i), "expiresAt", i.getExpiresAt(), "createdAt", i.getCreatedAt())).toList());
        return m;
    }

    public static String effective(Invitation i) { return "PENDING".equals(i.getStatus()) && i.getExpiresAt().isBefore(Instant.now()) ? "EXPIRED" : i.getStatus(); }

    public Map<String, Object> stats() {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String s : List.of("ACTIVE", "INVITED", "SUSPENDED", "PENDING")) m.put(s.toLowerCase(), profiles.countByStatusAndDeletedAtIsNull(s));
        m.put("pendingInvitations", invitations.countByStatus("PENDING"));
        m.put("recentActivity", history.findTop10ByOrderByCreatedAtDesc());
        return m;
    }

    // ---- mutations ----------------------------------------------------------------------------------------------------------

    public AdminProfile rename(AuthUser caller, UUID id, String fullName, int version) {
        down.requirePermission(caller.userId(), caller.userType(), "MANAGE_ADMINS");
        AdminProfile p = get(id);
        if (p.getVersion() != version) throw ApiException.conflict("STALE_VERSION", "This admin was changed by someone else; reload and try again");
        p.setFullName(fullName.trim());
        try { return profiles.saveAndFlush(p); }
        catch (org.springframework.orm.ObjectOptimisticLockingFailureException e) { throw ApiException.conflict("STALE_VERSION", "This admin was changed by someone else; reload and try again"); }
    }

    public AdminProfile changeStatus(AuthUser caller, UUID id, String target, String reason) {
        down.requirePermission(caller.userId(), caller.userType(), "MANAGE_ADMINS");
        AdminProfile actor = actor(caller);
        AdminProfile p = get(id);
        if (p.getId().equals(actor.getId())) throw ApiException.forbidden("SELF_CHANGE", "You cannot change your own status");
        if (p.getAdminCode().startsWith("SUPER")) throw ApiException.forbidden("SUPER_ADMIN_LOCKED", "A Super Admin cannot be suspended");
        boolean ok = ("SUSPENDED".equals(target) && "ACTIVE".equals(p.getStatus())) || ("ACTIVE".equals(target) && "SUSPENDED".equals(p.getStatus()));
        if (!ok) throw ApiException.conflict("INVALID_TRANSITION", "Cannot change status from " + p.getStatus() + " to " + target);
        down.setStatus(p.getUserId(), target); // identity first: if it fails nothing local changed
        return tx.execute(s -> {
            AdminProfile x = profiles.findById(id).orElseThrow();
            String from = x.getStatus(); x.setStatus(target); x = profiles.save(x);
            record(id, from, target, reason, actor.getId());
            outbox(id, "AdminStatusChanged", "{\"adminId\":\"" + id + "\",\"status\":\"" + target + "\"}");
            return x;
        });
    }

    public Assignment assign(AuthUser caller, UUID adminId, String scopeType, UUID scopeValue) {
        down.requirePermission(caller.userId(), caller.userType(), "MANAGE_ADMINS");
        AdminProfile actor = actor(caller);
        AdminProfile p = get(adminId);
        if (!SCOPE_TYPES.contains(scopeType)) throw ApiException.badRequest("INVALID_SCOPE", "Scope type must be one of " + SCOPE_TYPES);
        if (assignments.existsByAdminIdAndScopeTypeAndScopeValueAndRevokedAtIsNull(adminId, scopeType, scopeValue)) throw ApiException.conflict("SCOPE_EXISTS", "This scope is already assigned");
        Assignment a = new Assignment(); a.setId(UUID.randomUUID()); a.setAdminId(p.getId()); a.setScopeType(scopeType); a.setScopeValue(scopeValue); a.setAssignedByAdminId(actor.getId());
        return assignments.save(a);
    }

    public void revokeAssignment(AuthUser caller, UUID adminId, UUID assignmentId) {
        down.requirePermission(caller.userId(), caller.userType(), "MANAGE_ADMINS");
        Assignment a = assignments.findById(assignmentId).filter(x -> x.getAdminId().equals(adminId)).orElseThrow(() -> ApiException.notFound("ASSIGNMENT_NOT_FOUND", "Assignment not found"));
        if (a.getRevokedAt() != null) throw ApiException.conflict("ALREADY_REVOKED", "Assignment already revoked");
        a.setRevokedAt(Instant.now()); assignments.save(a);
    }

    public Map<String, Object> me(AuthUser caller) {
        AdminProfile p = actor(caller);
        return Map.of("profile", p, "assignments", assignments.findByAdminIdAndRevokedAtIsNull(p.getId()));
    }

    // ---- helpers -----------------------------------------------------------------------------------------------------------

    void record(UUID adminId, String from, String to, String reason, UUID by) {
        StatusHistory h = new StatusHistory(); h.setId(UUID.randomUUID()); h.setAdminId(adminId); h.setFromStatus(from); h.setToStatus(to); h.setReason(reason); h.setChangedByAdminId(by);
        history.save(h);
    }

    void outbox(UUID aggregate, String type, String json) {
        jdbc.update("insert into outbox_events (aggregate_id, event_type, payload) values (?, ?, ?::jsonb)", aggregate, type, json);
    }
}