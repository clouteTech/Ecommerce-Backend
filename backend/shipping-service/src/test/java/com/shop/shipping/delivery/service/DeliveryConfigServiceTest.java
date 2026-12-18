package com.shop.shipping.delivery.service;

import com.shop.common.web.ApiException;
import com.shop.shipping.delivery.api.dto.DeliveryDtos.RuleBand;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DeliveryConfigServiceTest {
    static RuleBand b(int min, Integer max, int dMin, int dMax) { return new RuleBand(BigDecimal.valueOf(min), max == null ? null : BigDecimal.valueOf(max), dMin, dMax); }

    @Test void acceptsTheRequiredDefaultBands() {
        assertDoesNotThrow(() -> DeliveryConfigService.validateBands(List.of(b(0, 50, 1, 2), b(50, 200, 2, 3), b(200, 500, 3, 5), b(500, 1000, 5, 7), b(1000, null, 7, 10))));
    }

    @Test void rejectsGapsOverlapsAndBadRanges() {
        assertThrows(ApiException.class, () -> DeliveryConfigService.validateBands(List.of(b(10, null, 1, 2))));                    // does not start at 0
        assertThrows(ApiException.class, () -> DeliveryConfigService.validateBands(List.of(b(0, 50, 1, 2), b(60, null, 2, 3))));    // gap
        assertThrows(ApiException.class, () -> DeliveryConfigService.validateBands(List.of(b(0, 50, 1, 2), b(50, 200, 2, 3))));     // last band bounded
        assertThrows(ApiException.class, () -> DeliveryConfigService.validateBands(List.of(b(0, 50, 3, 2), b(50, null, 2, 3))));    // min days > max days
    }

    @Test void parsesQuotedCsvFields() {
        assertEquals(List.of("560001", "M.G.Road S.O", "Bangalore, Urban", "12.97"), DeliveryConfigService.parseCsvLine("560001,M.G.Road S.O,\"Bangalore, Urban\",12.97"));
        assertEquals(List.of("a\"b", ""), DeliveryConfigService.parseCsvLine("\"a\"\"b\","));
        assertNull(DeliveryConfigService.num("NA")); assertEquals(12.5, DeliveryConfigService.num(" 12.5 "));
        assertFalse(DeliveryConfigService.inIndia(51.5, -0.1)); assertTrue(DeliveryConfigService.inIndia(12.97, 77.59));
    }
}
