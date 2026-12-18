package com.shop.shipping.delivery.service;

import com.shop.shipping.delivery.api.dto.DeliveryDtos.Destination;
import com.shop.shipping.delivery.api.dto.DeliveryDtos.PincodeStatus;
import com.shop.shipping.delivery.api.dto.DeliveryDtos.ServiceabilityResponse;
import com.shop.shipping.delivery.domain.DeliveryEntities.PincodeServiceability;
import com.shop.shipping.delivery.repo.PincodeServiceabilityRepository;
import com.shop.shipping.delivery.service.PincodeDirectoryService.PincodeInfo;
import com.shop.shipping.domain.Entities.Carrier;
import com.shop.shipping.domain.repo.CarrierRepository;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Decides whether a pincode can be delivered to: it must be a real pincode (directory/geocoder), be covered by a serviceability row
 * (exact pincode, else its 3-digit sorting district), and have at least one active courier. EXPRESS additionally needs express coverage.
 */
@Service
public class PincodeServiceabilityService {
    public record Serviceability(PincodeInfo pincode, PincodeStatus status, String message, PincodeServiceability rule, List<String> carriers) {
        public boolean serviceable() { return status == PincodeStatus.SERVICEABLE; }
        public int additionalTransitDays() { return rule == null ? 0 : rule.getAdditionalTransitDays(); }
        public boolean codAvailable() { return serviceable() && rule.isCodAvailable(); }
        public Destination destination() { return pincode.found() ? new Destination(pincode.pincode(), pincode.placeName(), pincode.district(), pincode.state()) : null; }
    }

    private final PincodeDirectoryService directory; private final PincodeServiceabilityRepository rules; private final CarrierRepository carriers;

    public PincodeServiceabilityService(PincodeDirectoryService directory, PincodeServiceabilityRepository rules, CarrierRepository carriers) { this.directory = directory; this.rules = rules; this.carriers = carriers; }

    public Serviceability check(String pincode, String shippingMethod) {
        PincodeInfo info = directory.resolve(pincode);
        if (!info.found()) return new Serviceability(info, PincodeStatus.INVALID_PINCODE, "This is not a valid Indian pincode. Please check and try again.", null, List.of());
        Optional<PincodeServiceability> rule = rules.matching(info.pincode(), info.pincode().substring(0, 3)).stream().findFirst();   // exact pincode first
        String where = info.placeName() != null ? " (" + info.placeName() + ")" : "";
        if (rule.isEmpty() || !rule.get().isServiceable())
            return new Serviceability(info, PincodeStatus.NOT_SERVICEABLE, "Sorry, we do not deliver to " + info.pincode() + where + " yet.", rule.orElse(null), List.of());
        List<String> couriers = availableCarriers(rule.get());
        if (couriers.isEmpty()) return new Serviceability(info, PincodeStatus.NOT_SERVICEABLE, "No courier is currently available for " + info.pincode() + ".", rule.get(), List.of());
        if ("EXPRESS".equals(shippingMethod) && !rule.get().isExpressAvailable())
            return new Serviceability(info, PincodeStatus.NOT_SERVICEABLE, "Express delivery is not available for " + info.pincode() + ". Choose standard delivery.", rule.get(), couriers);
        return new Serviceability(info, PincodeStatus.SERVICEABLE, "Delivery available to " + info.pincode() + where + ".", rule.get(), couriers);
    }

    public ServiceabilityResponse response(Serviceability s) {
        boolean ok = s.serviceable();
        return new ServiceabilityResponse(s.pincode().pincode(), s.pincode().found(), ok, s.status(), s.message(), s.destination(),
                s.codAvailable(), ok && s.rule().isExpressAvailable(), s.carriers());
    }

    List<String> availableCarriers(PincodeServiceability rule) {
        List<String> active = carriers.findAllByOrderByNameAsc().stream().filter(Carrier::isActive).map(Carrier::getCode).toList();
        if (rule.getCarrierCodes() == null || rule.getCarrierCodes().isBlank()) return active;
        Set<String> allowed = Arrays.stream(rule.getCarrierCodes().split(",")).map(String::trim).filter(c -> !c.isEmpty()).collect(Collectors.toSet());
        return active.stream().filter(allowed::contains).toList();
    }
}
