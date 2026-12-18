package com.shop.seller.api;

import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import com.shop.seller.service.SellerService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class SellerReviewPermissionTest {
    private final SellerService service = mock(SellerService.class);
    private final SellerController controller = new SellerController(service);
    private final AuthUser admin = new AuthUser(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));

    @Test
    void staffReadsStopBeforeAnySellerDataWhenPermissionIsMissing() {
        doThrow(ApiException.forbidden("PERMISSION_DENIED", "no")).when(service).requireReviewer(admin);
        UUID id = UUID.randomUUID();

        assertThatThrownBy(() -> controller.list(admin, null, null, 0, 20)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> controller.stats(admin)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> controller.detail(admin, id)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> controller.adminFile(admin, id, id)).isInstanceOf(ApiException.class);

        verify(service, times(4)).requireReviewer(admin);
        verifyNoMoreInteractions(service);
    }
}
