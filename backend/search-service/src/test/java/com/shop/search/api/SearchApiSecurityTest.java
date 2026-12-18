package com.shop.search.api;

import com.shop.common.security.JwtService;
import com.shop.common.web.ApiException;
import com.shop.search.config.Config;
import com.shop.search.service.SearchService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Product search is public for reading; reindex and status are admin-only. */
@WebMvcTest(SearchController.class)
@Import(Config.class)
@TestPropertySource(properties = {"app.jwt-secret=" + SearchApiSecurityTest.SECRET, "app.access-ttl-seconds=900", "app.internal-api-key=internal-key-0123456789",
        "app.authz-url=http://127.0.0.1:1", "app.catalog-url=http://127.0.0.1:1", "app.opensearch-url=http://127.0.0.1:1", "app.index=products_search"})
class SearchApiSecurityTest {
    static final String SECRET = "search-test-secret-search-test-secret-12345";

    @Autowired MockMvc mvc;
    @MockitoBean SearchService svc;

    private static String bearer(String type, String... roles) {
        return "Bearer " + new JwtService(SECRET, 600).issue(UUID.randomUUID(), type, List.of(roles));
    }

    @Test
    void anonymousVisitorsCanSearchAndGetSuggestions() throws Exception {
        when(svc.search(any(), any(), any(), any(), any(), any(), anyInt(), anyInt())).thenReturn(Map.of("items", List.of(), "total", 0));
        when(svc.suggest("mu")).thenReturn(List.of("Mug", "Mud guard"));
        mvc.perform(get("/api/search/products")).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/search/suggest").param("q", "mu")).andExpect(status().isOk()).andExpect(jsonPath("$[1]").value("Mud guard"));
    }

    @Test
    void searchParametersAreBoundWithStorefrontDefaults() throws Exception {
        when(svc.search(any(), any(), any(), any(), any(), any(), anyInt(), anyInt())).thenReturn(Map.of());
        mvc.perform(get("/api/search/products")).andExpect(status().isOk());
        verify(svc).search(isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(0), eq(12));
        mvc.perform(get("/api/search/products").param("q", "mug").param("categoryId", "c1").param("brand", "Acme").param("minPrice", "10.5")
                .param("maxPrice", "99").param("sort", "price_asc").param("page", "2").param("size", "24")).andExpect(status().isOk());
        verify(svc).search(eq("mug"), eq("c1"), eq("Acme"), eq(10.5), eq(99.0), eq("price_asc"), eq(2), eq(24));
    }

    @Test
    void nonNumericPriceOrPagingIsA400() throws Exception {
        mvc.perform(get("/api/search/products").param("minPrice", "cheap")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        mvc.perform(get("/api/search/products").param("page", "first")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/search/products").param("size", "1.5")).andExpect(status().isBadRequest());
        verifyNoInteractions(svc);
    }

    @Test
    void suggestWithoutQIs400() throws Exception {
        mvc.perform(get("/api/search/suggest")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MISSING_PARAMETER"));
    }

    @Test
    void anUnavailableEngineIs503WithAStructuredBody() throws Exception {
        when(svc.search(any(), any(), any(), any(), any(), any(), anyInt(), anyInt())).thenThrow(new ApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "SEARCH_UNAVAILABLE", "Search is unavailable"));
        mvc.perform(get("/api/search/products").param("q", "x")).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("SEARCH_UNAVAILABLE"));
    }

    @Test
    void publicSearchIsReadOnlyOverGet() throws Exception {
        mvc.perform(post("/api/search/products")).andExpect(status().isUnauthorized());
        verifyNoInteractions(svc);
    }

    @Test
    void reindexAndStatusRequireAnAdmin() throws Exception {
        mvc.perform(post("/api/admin/search/reindex")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/search/status")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/admin/search/reindex").header("Authorization", bearer("CUSTOMER", "CUSTOMER"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/search/status").header("Authorization", bearer("SELLER", "SELLER"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/search/reindex").header("Authorization", "Bearer " + new JwtService(SECRET, -10).issue(UUID.randomUUID(), "ADMIN", List.of("ADMIN")))).andExpect(status().isUnauthorized());
        verifyNoInteractions(svc);
    }

    @Test
    void adminsCanReindexAndReadStatus() throws Exception {
        when(svc.reindex(any())).thenReturn(Map.of("indexed", 12));
        when(svc.status(any())).thenReturn(Map.of("opensearch", "UP"));
        mvc.perform(post("/api/admin/search/reindex").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isOk()).andExpect(jsonPath("$.indexed").value(12));
        mvc.perform(get("/api/admin/search/status").header("Authorization", bearer("SUPER_ADMIN", "SUPER_ADMIN"))).andExpect(status().isOk()).andExpect(jsonPath("$.opensearch").value("UP"));
    }

    @Test
    void reindexByAnAdminWithoutThePermissionIs403() throws Exception {
        when(svc.reindex(any())).thenThrow(ApiException.forbidden("PERMISSION_DENIED", "You do not have the MANAGE_PLATFORM_CONFIG permission"));
        mvc.perform(post("/api/admin/search/reindex").header("Authorization", bearer("ADMIN", "ADMIN"))).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PERMISSION_DENIED"));
    }
}
