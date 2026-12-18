package com.shop.shipping.delivery.repo;

import com.shop.shipping.delivery.domain.DeliveryEntities.*;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PincodeServiceabilityRepository extends JpaRepository<PincodeServiceability, UUID> {
    Optional<PincodeServiceability> findByPincodePrefix(String prefix);
    /** Exact pincode and its 3-digit sorting district; the caller prefers the longer (exact) match. */
    @Query("select s from PincodeServiceability s where s.pincodePrefix in (:exact, :district) order by length(s.pincodePrefix) desc")
    List<PincodeServiceability> matching(@Param("exact") String exact, @Param("district") String district);
    List<PincodeServiceability> findAllByOrderByPincodePrefixAsc();
}
