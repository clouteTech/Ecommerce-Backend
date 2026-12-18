package com.shop.shipping.delivery;

import com.shop.shipping.delivery.api.dto.DeliveryDtos.PincodeStatus;
import com.shop.shipping.delivery.api.dto.DeliveryDtos.ServiceabilityResponse;
import com.shop.shipping.delivery.domain.DeliveryEntities.PincodeServiceability;
import com.shop.shipping.delivery.geo.GeoPoint;
import com.shop.shipping.delivery.repo.PincodeServiceabilityRepository;
import com.shop.shipping.delivery.service.PincodeDirectoryService;
import com.shop.shipping.delivery.service.PincodeDirectoryService.PincodeInfo;
import com.shop.shipping.delivery.service.PincodeServiceabilityService;
import com.shop.shipping.domain.Entities.Carrier;
import com.shop.shipping.domain.repo.CarrierRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PincodeServiceabilityServiceTest {
    @Mock PincodeDirectoryService directory;
    @Mock PincodeServiceabilityRepository rules;
    @Mock CarrierRepository carriers;
    PincodeServiceabilityService svc;

    @BeforeEach void setUp() { svc = new PincodeServiceabilityService(directory, rules, carriers); }

    static PincodeInfo real(String pin) { return new PincodeInfo(pin, true, new GeoPoint(12.97, 77.59), "Place", "District", "Karnataka"); }
    static PincodeServiceability rule(String prefix, boolean serviceable, String carriers, boolean express) {
        PincodeServiceability r = new PincodeServiceability(); r.setPincodePrefix(prefix); r.setServiceable(serviceable); r.setCarrierCodes(carriers); r.setExpressAvailable(express); r.setCodAvailable(true); return r;
    }
    static Carrier carrier(String code, boolean active) { Carrier c = new Carrier(); c.setCode(code); c.setName(code); c.setActive(active); return c; }

    @Test void invalidPincode() {
        when(directory.resolve("999999")).thenReturn(new PincodeInfo("999999", false, null, null, null, null));
        ServiceabilityResponse r = svc.response(svc.check("999999", null));
        assertFalse(r.valid()); assertFalse(r.serviceable()); assertEquals(PincodeStatus.INVALID_PINCODE, r.status());
        verifyNoInteractions(rules);
    }

    @Test void validButNotServiceableWhenNoRuleCoversIt() {
        when(directory.resolve("682001")).thenReturn(real("682001"));
        when(rules.matching("682001", "682")).thenReturn(List.of());
        ServiceabilityResponse r = svc.response(svc.check("682001", null));
        assertTrue(r.valid()); assertFalse(r.serviceable()); assertEquals(PincodeStatus.NOT_SERVICEABLE, r.status());
    }

    @Test void serviceableThroughTheSortingDistrict() {
        when(directory.resolve("560001")).thenReturn(real("560001"));
        when(rules.matching("560001", "560")).thenReturn(List.of(rule("560", true, null, false)));
        when(carriers.findAllByOrderByNameAsc()).thenReturn(List.of(carrier("BLUEDART", true), carrier("INDIAPOST", false)));
        ServiceabilityResponse r = svc.response(svc.check("560001", null));
        assertEquals(PincodeStatus.SERVICEABLE, r.status()); assertTrue(r.codAvailable()); assertEquals(List.of("BLUEDART"), r.carriers());
    }

    @Test void anExactPincodeRuleOverridesItsDistrict() {
        when(directory.resolve("560100")).thenReturn(real("560100"));
        when(rules.matching("560100", "560")).thenReturn(List.of(rule("560100", false, null, false), rule("560", true, null, false)));   // repository orders exact first
        assertEquals(PincodeStatus.NOT_SERVICEABLE, svc.check("560100", null).status());
    }

    @Test void noActiveCourierMeansNotServiceable() {
        when(directory.resolve("560001")).thenReturn(real("560001"));
        when(rules.matching("560001", "560")).thenReturn(List.of(rule("560", true, "DELHIVERY", false)));
        when(carriers.findAllByOrderByNameAsc()).thenReturn(List.of(carrier("BLUEDART", true)));
        assertEquals(PincodeStatus.NOT_SERVICEABLE, svc.check("560001", null).status());
    }

    @Test void expressNeedsExpressCoverage() {
        when(directory.resolve("560001")).thenReturn(real("560001"));
        when(rules.matching("560001", "560")).thenReturn(List.of(rule("560", true, null, false)));
        when(carriers.findAllByOrderByNameAsc()).thenReturn(List.of(carrier("BLUEDART", true)));
        assertEquals(PincodeStatus.NOT_SERVICEABLE, svc.check("560001", "EXPRESS").status());
        assertEquals(PincodeStatus.SERVICEABLE, svc.check("560001", "STANDARD").status());
    }
}
