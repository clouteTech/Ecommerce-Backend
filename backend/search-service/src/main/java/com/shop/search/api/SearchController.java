package com.shop.search.api;

import com.shop.common.security.AuthUser;
import com.shop.search.service.SearchService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
public class SearchController {
    private final SearchService svc;
    public SearchController(SearchService svc) { this.svc = svc; }

    @GetMapping("/api/search/products")
    public Map<String, Object> search(@RequestParam(required = false) String q, @RequestParam(required = false) String categoryId, @RequestParam(required = false) String brand, @RequestParam(required = false) Double minPrice,
                                      @RequestParam(required = false) Double maxPrice, @RequestParam(required = false) String sort, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "12") int size) {
        return svc.search(q, categoryId, brand, minPrice, maxPrice, sort, page, size);
    }
    @GetMapping("/api/search/suggest") public List<String> suggest(@RequestParam String q) { return svc.suggest(q); }

    @PostMapping("/api/admin/search/reindex") public Map<String, Object> reindex(@AuthenticationPrincipal AuthUser u) { return svc.reindex(u); }
    @GetMapping("/api/admin/search/status") public Map<String, Object> status(@AuthenticationPrincipal AuthUser u) { return svc.status(u); }
}
