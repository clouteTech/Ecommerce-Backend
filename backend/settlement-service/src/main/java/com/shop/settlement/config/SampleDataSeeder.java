package com.shop.settlement.config;

import com.shop.settlement.domain.Entities.Rule;
import com.shop.settlement.domain.repo.RuleRepository;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.UUID;

/** Default global commission rule. Idempotent. */
@Component
public class SampleDataSeeder implements ApplicationRunner {
    private final RuleRepository rules; private final AppProps props;
    public SampleDataSeeder(RuleRepository rules, AppProps props) { this.rules = rules; this.props = props; }

    @Override
    public void run(ApplicationArguments args) {
        if (!props.seedEnabled() || rules.count() > 0) return;
        Rule r = new Rule(); r.setId(UUID.fromString("00000000-0000-0000-0015-000000000001")); r.setScopeType("GLOBAL"); r.setRatePercent(props.defaultCommissionPercent().setScale(2)); rules.save(r);
    }
}
