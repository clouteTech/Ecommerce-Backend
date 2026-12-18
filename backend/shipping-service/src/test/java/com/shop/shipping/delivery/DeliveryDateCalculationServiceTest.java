package com.shop.shipping.delivery;

import com.shop.shipping.delivery.config.DeliveryProperties;
import com.shop.shipping.delivery.service.DeliveryDateCalculationService;
import com.shop.shipping.delivery.service.DeliveryDateCalculationService.DeliveryWindow;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class DeliveryDateCalculationServiceTest {
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    static final LocalTime CUTOFF = LocalTime.of(14, 0);

    static DeliveryProperties props(boolean saturdayWorks) {
        return new DeliveryProperties("Asia/Kolkata", CUTOFF, saturdayWorks, 24, "haversine", new DeliveryProperties.Geocoding("none", "", "", 0, 0, 1000, 7));
    }
    final DeliveryDateCalculationService svc = new DeliveryDateCalculationService(props(true));

    static ZonedDateTime at(String date, int hour) { return LocalDate.parse(date).atTime(hour, 0).atZone(IST); }

    @Test void beforeCutoffOnAWeekdayShipsAfterProcessingAndSkipsSunday() {
        // Thu 2026-12-17 10:00, 1 processing day -> dispatch Fri 18; +2..3 transit -> Sat 19 .. Mon 21 (Sunday 20 skipped)
        DeliveryWindow w = svc.calculate(at("2026-12-17", 10), CUTOFF, 1, 1, 2, Set.of());
        assertEquals(LocalDate.parse("2026-12-17"), w.dayZero());
        assertEquals(LocalDate.parse("2026-12-18"), w.dispatchDate());
        assertEquals(LocalDate.parse("2026-12-19"), w.estimatedDeliveryStart());
        assertEquals(LocalDate.parse("2026-12-21"), w.estimatedDeliveryEnd());
    }

    @Test void afterCutoffStartsTheNextBusinessDay() {
        DeliveryWindow w = svc.calculate(at("2026-12-17", 15), CUTOFF, 0, 1, 1, Set.of());
        assertEquals(LocalDate.parse("2026-12-18"), w.dayZero());
        assertEquals(LocalDate.parse("2026-12-19"), w.estimatedDeliveryEnd());
    }

    @Test void orderOnSundayStartsMonday() {
        DeliveryWindow w = svc.calculate(at("2026-12-20", 9), CUTOFF, 0, 0, 0, Set.of());
        assertEquals(DayOfWeek.MONDAY, w.dayZero().getDayOfWeek());
        assertEquals(LocalDate.parse("2026-12-21"), w.estimatedDeliveryStart());
    }

    @Test void holidaysAreSkipped() {
        // Thu 24 Dec, 0 processing, 1..2 transit: Fri 25 (Christmas) skipped -> Sat 26 .. Mon 28
        DeliveryWindow w = svc.calculate(at("2026-12-24", 9), CUTOFF, 0, 1, 2, Set.of(LocalDate.parse("2026-12-25")));
        assertEquals(LocalDate.parse("2026-12-26"), w.estimatedDeliveryStart());
        assertEquals(LocalDate.parse("2026-12-28"), w.estimatedDeliveryEnd());
    }

    @Test void warehouseProcessingDaysDelayDispatch() {
        DeliveryWindow fast = svc.calculate(at("2026-12-14", 9), CUTOFF, 0, 2, 3, Set.of());
        DeliveryWindow slow = svc.calculate(at("2026-12-14", 9), CUTOFF, 3, 2, 3, Set.of());
        assertEquals(LocalDate.parse("2026-12-14"), fast.dispatchDate());
        assertEquals(LocalDate.parse("2026-12-17"), slow.dispatchDate());
        assertEquals(LocalDate.parse("2026-12-17"), fast.estimatedDeliveryEnd());   // Mon 14 + 3 business days
        assertEquals(LocalDate.parse("2026-12-21"), slow.estimatedDeliveryEnd());   // Thu 17 + 3 business days, Sunday 20 skipped
    }

    @Test void saturdayCanBeANonWorkingDay() {
        DeliveryDateCalculationService fiveDay = new DeliveryDateCalculationService(props(false));
        // Fri 18 Dec, 0 processing, 1 transit -> Mon 21 (Sat and Sun skipped)
        assertEquals(LocalDate.parse("2026-12-21"), fiveDay.calculate(at("2026-12-18", 9), CUTOFF, 0, 1, 1, Set.of()).estimatedDeliveryEnd());
        assertEquals(LocalDate.parse("2026-12-19"), svc.calculate(at("2026-12-18", 9), CUTOFF, 0, 1, 1, Set.of()).estimatedDeliveryEnd());
    }

    @Test void addBusinessDaysNeverLandsOnSunday() {
        for (int n = 0; n < 30; n++) assertNotEquals(DayOfWeek.SUNDAY, svc.addBusinessDays(LocalDate.parse("2026-12-19"), n + 1, Set.of()).getDayOfWeek());
    }

    @Test void rejectsInvertedRanges() {
        assertThrows(IllegalArgumentException.class, () -> svc.calculate(at("2026-12-17", 9), CUTOFF, 0, 3, 2, Set.of()));
    }
}
