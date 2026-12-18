package com.shop.catalog.service;

import com.shop.common.security.AuthUser;
import com.shop.common.web.ApiException;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Each staff product action must be refused without its own permission, before any data is read or written. */
class StaffProductPermissionTest {

    private final Downstream down = mock(Downstream.class);
    private final AuthUser john = new AuthUser(UUID.randomUUID(), "ADMIN", List.of("ADMIN"));

    private CatalogService service() {
        var constructor = CatalogService.class.getConstructors()[0];
        Object[] args = java.util.Arrays.stream(constructor.getParameterTypes()).map(t -> t == Downstream.class ? down : mock(t)).toArray();
        try { return (CatalogService) constructor.newInstance(args); } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    private void deny(String permission) {
        doThrow(ApiException.forbidden("PERMISSION_DENIED", permission)).when(down).require(eq(john.userId()), eq("ADMIN"), eq(permission), anyMap());
    }

    @Test void createNeedsProductCreate() {
        deny("PRODUCT_CREATE");
        assertThatThrownBy(() -> service().staffCreate(john, UUID.randomUUID(), null)).isInstanceOf(ApiException.class);
        verify(down, never()).sellerById(any());
    }
    @Test void updateNeedsProductUpdate() {
        deny("PRODUCT_UPDATE");
        assertThatThrownBy(() -> service().staffUpdate(john, "p1", null)).isInstanceOf(ApiException.class);
    }
    @Test void deleteNeedsProductDelete() {
        deny("PRODUCT_DELETE");
        assertThatThrownBy(() -> service().staffArchive(john, "p1")).isInstanceOf(ApiException.class);
        verify(down).require(john.userId(), "ADMIN", "PRODUCT_DELETE", Map.of());
    }
    @Test void exportNeedsProductExport() {
        deny("PRODUCT_EXPORT");
        assertThatThrownBy(() -> service().staffExport(john)).isInstanceOf(ApiException.class);
    }
    @Test void csvCellsAreQuotedAndFormulasNeutralised() {
        assertThat(CatalogService.cell("=HYPERLINK(\"x\")")).isEqualTo("\"'=HYPERLINK(\"\"x\"\")\"");
        assertThat(CatalogService.cell(null)).isEqualTo("\"\"");
        assertThat(CatalogService.cell("Phone, 5G")).isEqualTo("\"Phone, 5G\"");
    }
}
