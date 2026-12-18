package com.shop.shipping.config;

import com.shop.shipping.domain.Entities.Carrier;
import com.shop.shipping.domain.repo.CarrierRepository;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.UUID;

/** Default carriers (configuration data). Idempotent. */
@Component
public class SampleDataSeeder implements ApplicationRunner {
    private final CarrierRepository carriers; private final AppProps props;
    public SampleDataSeeder(CarrierRepository carriers, AppProps props) { this.carriers = carriers; this.props = props; }

    @Override
    public void run(ApplicationArguments args) {
        if (!props.seedEnabled() || carriers.count() > 0) return;
        carrier("EXPRESSBEES", "ExpressBees Logistics", "EB", 3); carrier("BLUEDART", "Blue Dart", "BD", 2); carrier("INDIAPOST", "India Post", "IP", 6);
    }

    private void carrier(String code, String name, String prefix, int days) {
        Carrier c = new Carrier(); c.setId(UUID.nameUUIDFromBytes(("carrier-" + code).getBytes())); c.setCode(code); c.setName(name); c.setTrackingPrefix(prefix); c.setEstDays(days); carriers.save(c);
    }
}
