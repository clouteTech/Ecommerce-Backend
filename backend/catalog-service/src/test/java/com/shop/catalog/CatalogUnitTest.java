package com.shop.catalog;

import com.shop.catalog.service.CatalogService;
import com.shop.catalog.service.ImageStorage;
import com.shop.common.web.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Sort;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class CatalogUnitTest {
    @Test void detectsImageTypesByContent() {
        assertEquals("image/png", ImageStorage.detectType(new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0}));
        assertEquals("image/jpeg", ImageStorage.detectType(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0}));
        assertEquals("image/webp", ImageStorage.detectType("RIFF....WEBPVP8 ".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test void refusesNonImagesWhateverTheExtension() {
        for (byte[] bad : new byte[][]{"GIF89a....".getBytes(StandardCharsets.US_ASCII), "<svg onload=alert(1)>".getBytes(StandardCharsets.US_ASCII), "%PDF-1.4 x".getBytes(StandardCharsets.US_ASCII), new byte[0]})
            assertEquals("UNSUPPORTED_FILE", assertThrows(ApiException.class, () -> ImageStorage.detectType(bad)).code());
    }

    @Test void slugsAreUrlSafe() {
        assertEquals("home-kitchen", CatalogService.slugify("Home & Kitchen"));
        assertEquals("cafe-creme", CatalogService.slugify("Café Crème"));
        assertEquals("a-b", CatalogService.slugify("  --A__B--  "));
    }

    @Test void sortsMapToStableOrders() {
        assertEquals(Sort.Direction.ASC, CatalogService.sortOf("price_asc").getOrderFor("minPrice").getDirection());
        assertEquals(Sort.Direction.DESC, CatalogService.sortOf("price_desc").getOrderFor("minPrice").getDirection());
        assertEquals(Sort.Direction.DESC, CatalogService.sortOf("rating").getOrderFor("ratingAvg").getDirection());
        assertEquals(Sort.Direction.DESC, CatalogService.sortOf("anything-else").getOrderFor("createdAt").getDirection());
    }
}
