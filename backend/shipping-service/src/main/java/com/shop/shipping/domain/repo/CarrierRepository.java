package com.shop.shipping.domain.repo;

import com.shop.shipping.domain.Entities.Carrier;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CarrierRepository extends JpaRepository<Carrier, java.util.UUID> {
    java.util.Optional<Carrier> findByCodeAndActiveTrue(String code);
    java.util.Optional<Carrier> findByCode(String code);
    java.util.List<Carrier> findAllByOrderByNameAsc();
}
