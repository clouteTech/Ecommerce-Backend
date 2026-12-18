package com.shop.identity.api;

import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.identity.domain.repo.UserRepository;
import com.shop.identity.service.AuthService;
import com.shop.identity.service.AuthzClient;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class UserAdminPermissionTest {
    private final UserRepository users = mock(UserRepository.class);
    private final AuthzClient authz = mock(AuthzClient.class);
    private final UserAdminController controller = new UserAdminController(users, authz, mock(AuthService.class));
    private final AuthUser admin = new AuthUser(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));

    @Test
    void userListIsRefusedWithoutManageUsers() {
        when(authz.check(any(), any(), eq("MANAGE_USERS"), anyMap())).thenReturn(new AuthzClient.Check(false, "NOT_GRANTED", null));

        assertThatThrownBy(() -> controller.list(admin, "", "", "", 0, 20))
                .isInstanceOf(ApiException.class).hasMessageContaining("MANAGE_USERS");
        verifyNoInteractions(users);
    }

    @Test
    void userListIsReturnedWithManageUsers() {
        when(authz.check(any(), any(), eq("MANAGE_USERS"), anyMap())).thenReturn(new AuthzClient.Check(true, "ALLOWED", null));
        when(users.search(any(), any(), any(), any())).thenReturn(new PageImpl<>(List.of()));

        assertThat(controller.list(admin, "", "", "", 0, 20).items()).isEmpty();
    }
}
