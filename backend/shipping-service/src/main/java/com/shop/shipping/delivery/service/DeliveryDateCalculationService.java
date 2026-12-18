package com.shop.shipping.delivery.service;

import com.shop.shipping.delivery.config.DeliveryProperties;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.Set;

/**
 * Turns an order time and the transit band into calendar dates, counting business days only.
 * <ol>
 *   <li>Day zero: the order date if it is a business day and the order is before the warehouse cut-off, else the next business day.</li>
 *   <li>Dispatch: day zero plus the warehouse's processing days (business days; 0 = ships on day zero).</li>
 *   <li>Delivery window: dispatch plus the band's minimum / maximum transit days (business days).</li>
 * </ol>
 * Non-business days are Sundays, Saturdays when app.delivery.saturday-is-business-day=false, and the given holidays.
 */
@Service
public class DeliveryDateCalculationService {
    public record DeliveryWindow(LocalDate dayZero, int processingDays, LocalDate dispatchDate, int minTransitDays, int maxTransitDays,
                                 LocalDate estimatedDeliveryStart, LocalDate estimatedDeliveryEnd) {}

    private final boolean saturdayIsBusinessDay;

    public DeliveryDateCalculationService(DeliveryProperties props) { this.saturdayIsBusinessDay = props.saturdayIsBusinessDay(); }

    /** @param orderTime the order (or enquiry) time already in the business time zone (IST). */
    public DeliveryWindow calculate(ZonedDateTime orderTime, LocalTime cutoff, int processingDays, int minTransitDays, int maxTransitDays, Set<LocalDate> holidays) {
        if (processingDays < 0 || minTransitDays < 0 || maxTransitDays < minTransitDays) throw new IllegalArgumentException("Invalid day counts");
        Set<LocalDate> off = holidays == null ? Set.of() : holidays;
        LocalDate orderDate = orderTime.toLocalDate();
        boolean beforeCutoff = cutoff == null || orderTime.toLocalTime().isBefore(cutoff);
        LocalDate dayZero = isBusinessDay(orderDate, off) && beforeCutoff ? orderDate : nextBusinessDay(orderDate, off);
        LocalDate dispatch = addBusinessDays(dayZero, processingDays, off);
        return new DeliveryWindow(dayZero, processingDays, dispatch, minTransitDays, maxTransitDays,
                addBusinessDays(dispatch, minTransitDays, off), addBusinessDays(dispatch, maxTransitDays, off));
    }

    public boolean isBusinessDay(LocalDate d, Set<LocalDate> holidays) {
        DayOfWeek w = d.getDayOfWeek();
        if (w == DayOfWeek.SUNDAY) return false;
        if (w == DayOfWeek.SATURDAY && !saturdayIsBusinessDay) return false;
        return !holidays.contains(d);
    }

    public LocalDate nextBusinessDay(LocalDate from, Set<LocalDate> holidays) {
        LocalDate d = from.plusDays(1);
        while (!isBusinessDay(d, holidays)) d = d.plusDays(1);
        return d;
    }

    /** n business days after {@code from} (from itself is not counted); n = 0 returns from unchanged. */
    public LocalDate addBusinessDays(LocalDate from, int n, Set<LocalDate> holidays) {
        LocalDate d = from;
        for (int left = n; left > 0; left--) d = nextBusinessDay(d, holidays);
        return d;
    }
}
