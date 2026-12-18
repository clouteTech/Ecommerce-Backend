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

public interface PincodeDirectoryRepository extends JpaRepository<PincodeDirectoryEntry, UUID> {
    Optional<PincodeDirectoryEntry> findByPincode(String pincode);
    List<PincodeDirectoryEntry> findByPincodeIn(Collection<String> pincodes);
}
