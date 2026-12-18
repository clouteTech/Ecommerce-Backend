package com.shop.authz.api;

import com.shop.authz.api.Dtos.*;
import com.shop.authz.service.AuthorizationService;
import com.shop.common.security.AuthUser;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
public class AccessController {

    private final AuthorizationService authz;
    private final com.shop.authz.service.ManagementService mgmt;
    public AccessController(AuthorizationService authz, com.shop.authz.service.ManagementService mgmt) { this.authz = authz; this.mgmt = mgmt; }

    /** For the React app: which roles/permissions does the signed-in user hold (drives permission-based UI visibility). */
    @GetMapping("/api/authz/me")
    public MyAccess me(@AuthenticationPrincipal AuthUser user) { return authz.myAccess(user.userId(), user.userType()); }

    public record InternalAssign(@jakarta.validation.constraints.NotNull java.util.UUID userId, @jakarta.validation.constraints.NotBlank String roleCode,
                                 @jakarta.validation.constraints.NotNull java.util.UUID assignedBy) {}

    @PostMapping("/api/internal/authz/assign")
    public AssignmentView assign(@Valid @RequestBody InternalAssign r) { return mgmt.assignByCode(r.assignedBy(), r.userId(), r.roleCode()); }

    /** Service-to-service decision point (needs X-Internal-Key; not exposed through the Gateway). */
    @PostMapping("/api/internal/authz/check")
    public CheckResponse check(@Valid @RequestBody CheckRequest r) { return authz.check(r); }
}