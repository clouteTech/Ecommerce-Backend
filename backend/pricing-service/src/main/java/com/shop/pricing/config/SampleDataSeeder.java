package com.shop.pricing.config;

import com.shop.pricing.domain.Entities.*;
import com.shop.pricing.domain.repo.*;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/** Sample coupons/promotions. Idempotent. */
@Component
public class SampleDataSeeder implements ApplicationRunner {
    private final CouponRepository coupons; private final PromotionRepository promotions; private final AppProps props;
    public SampleDataSeeder(CouponRepository coupons, PromotionRepository promotions, AppProps props) { this.coupons = coupons; this.promotions = promotions; this.props = props; }
    private static final UUID ADMIN = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Override
    public void run(ApplicationArguments args) {
        if (!props.seedEnabled() || coupons.count() > 0) return;
        Instant now = Instant.now();
        coupon("WELCOME10", "10% off your order (max 500)", "PERCENT", "10", "500.00", "500.00", null, 1, now.minus(1, ChronoUnit.DAYS), now.plus(365, ChronoUnit.DAYS));
        coupon("FLAT200", "200 off orders above 1500", "FIXED", "200", "1500.00", null, 1000, 2, now.minus(1, ChronoUnit.DAYS), now.plus(365, ChronoUnit.DAYS));
        coupon("EXPIRED5", "Expired sample coupon", "PERCENT", "5", "0", null, null, 1, now.minus(60, ChronoUnit.DAYS), now.minus(30, ChronoUnit.DAYS));
        Promotion p = new Promotion(); p.setId(UUID.randomUUID()); p.setName("Fashion Week: 15% off"); p.setKind("CAMPAIGN"); p.setDiscountType("PERCENT"); p.setDiscountValue(new BigDecimal("15.00"));
        p.setScopeType("CATEGORY"); p.setScopeValue("00000000-0000-0000-0005-000000000004"); p.setStartsAt(now.minus(1, ChronoUnit.DAYS)); p.setEndsAt(now.plus(90, ChronoUnit.DAYS)); p.setCreatedBy(ADMIN); promotions.save(p);
    }

    private void coupon(String code, String desc, String type, String value, String min, String max, Integer limit, int perUser, Instant from, Instant to) {
        Coupon c = new Coupon(); c.setId(UUID.randomUUID()); c.setCode(code); c.setDescription(desc); c.setDiscountType(type); c.setDiscountValue(new BigDecimal(value)); c.setMinOrderAmount(new BigDecimal(min));
        c.setMaxDiscount(max == null ? null : new BigDecimal(max)); c.setUsageLimit(limit); c.setPerUserLimit(perUser); c.setValidFrom(from); c.setValidTo(to); c.setCreatedBy(ADMIN); coupons.save(c);
    }
}
