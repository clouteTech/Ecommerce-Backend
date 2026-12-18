package com.shop.shipping.delivery;

import com.shop.common.web.ApiException;
import com.shop.shipping.delivery.config.DeliveryProperties;
import com.shop.shipping.delivery.domain.DeliveryEntities.PincodeDirectoryEntry;
import com.shop.shipping.delivery.geo.GeoPoint;
import com.shop.shipping.delivery.geo.GeocodingProvider;
import com.shop.shipping.delivery.geo.GeocodingProvider.GeocodingUnavailableException;
import com.shop.shipping.delivery.geo.GeocodingProvider.PincodeLocation;
import com.shop.shipping.delivery.repo.PincodeDirectoryRepository;
import com.shop.shipping.delivery.service.PincodeDirectoryService;
import com.shop.shipping.delivery.service.PincodeDirectoryService.PincodeInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.*;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PincodeDirectoryServiceTest {
    @Mock PincodeDirectoryRepository repo;
    @Mock GeocodingProvider geocoder;
    final Clock clock = Clock.fixed(Instant.parse("2026-12-17T05:00:00Z"), ZoneOffset.UTC);
    PincodeDirectoryService svc;

    @BeforeEach void setUp() {
        DeliveryProperties p = new DeliveryProperties("Asia/Kolkata", LocalTime.of(14, 0), true, 24, "haversine", new DeliveryProperties.Geocoding("nominatim", "", "", 0, 0, 1000, 7));
        svc = new PincodeDirectoryService(repo, geocoder, p, clock);
    }

    static PincodeDirectoryEntry entry(String pin, String status, Instant fetched) {
        PincodeDirectoryEntry e = new PincodeDirectoryEntry(); e.setPincode(pin); e.setLookupStatus(status); e.setFetchedAt(fetched); e.setSource("OSM_NOMINATIM");
        if ("FOUND".equals(status)) { e.setLatitude(new BigDecimal("12.979704")); e.setLongitude(new BigDecimal("77.594695")); e.setState("Karnataka"); e.setPlaceName("Sampangirama Nagar"); }
        return e;
    }

    @Test void validPincodeFromTheDirectoryNeedsNoExternalCall() {
        when(repo.findByPincode("560001")).thenReturn(Optional.of(entry("560001", "FOUND", clock.instant())));
        PincodeInfo i = svc.resolve("560001");
        assertTrue(i.found()); assertEquals("Karnataka", i.state()); assertEquals(12.979704, i.point().latitude(), 1e-9);
        verifyNoInteractions(geocoder);
    }

    @Test void malformedPincodesAreInvalidWithoutAnyLookup() {
        for (String bad : new String[]{"56001", "5600011", "056001", "56000A", "", " "}) assertFalse(svc.resolve(bad).found(), bad);
        verifyNoInteractions(repo, geocoder);
    }

    @Test void unknownPincodeIsLookedUpAndCached() {
        when(repo.findByPincode("411001")).thenReturn(Optional.empty());
        when(geocoder.lookup("411001")).thenReturn(Optional.of(new PincodeLocation("411001", new GeoPoint(18.532957, 73.879812), "Pune", "Pune", "Maharashtra")));
        when(geocoder.sourceName()).thenReturn("OSM_NOMINATIM");
        assertTrue(svc.resolve("411001").found());
        ArgumentCaptor<PincodeDirectoryEntry> saved = ArgumentCaptor.forClass(PincodeDirectoryEntry.class);
        verify(repo).saveAndFlush(saved.capture());
        assertEquals("FOUND", saved.getValue().getLookupStatus()); assertEquals(new BigDecimal("18.532957"), saved.getValue().getLatitude());
    }

    @Test void wellFormedButNonExistentPincodeIsInvalidAndNegativelyCached() {
        when(repo.findByPincode("999999")).thenReturn(Optional.empty());
        when(geocoder.lookup("999999")).thenReturn(Optional.empty());
        when(geocoder.sourceName()).thenReturn("OSM_NOMINATIM");
        assertFalse(svc.resolve("999999").found());
        verify(repo).saveAndFlush(argThat(e -> "NOT_FOUND".equals(e.getLookupStatus()) && e.getLatitude() == null));
    }

    @Test void freshNegativeCacheAvoidsRepeatedLookups() {
        when(repo.findByPincode("999999")).thenReturn(Optional.of(entry("999999", "NOT_FOUND", clock.instant().minus(Duration.ofDays(1)))));
        assertFalse(svc.resolve("999999").found());
        verifyNoInteractions(geocoder);
    }

    @Test void providerFailureIsA503NotAnInvalidPincode() {
        when(repo.findByPincode("682001")).thenReturn(Optional.empty());
        when(geocoder.lookup("682001")).thenThrow(new GeocodingUnavailableException("timeout"));
        ApiException e = assertThrows(ApiException.class, () -> svc.resolve("682001"));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, e.status()); assertEquals("PINCODE_LOOKUP_UNAVAILABLE", e.code());
        verify(repo, never()).saveAndFlush(any());
    }

    @Test void providerFailureFallsBackToTheLastKnownNegativeAnswer() {
        when(repo.findByPincode("999998")).thenReturn(Optional.of(entry("999998", "NOT_FOUND", clock.instant().minus(Duration.ofDays(30)))));
        when(geocoder.lookup("999998")).thenThrow(new GeocodingUnavailableException("down"));
        assertFalse(svc.resolve("999998").found());
    }

    @Test void pointOfSwallowsOutagesForWarehousePincodes() {
        when(repo.findByPincode("682001")).thenReturn(Optional.empty());
        when(geocoder.lookup("682001")).thenThrow(new GeocodingUnavailableException("down"));
        assertTrue(svc.pointOf("682001").isEmpty());
    }
}
