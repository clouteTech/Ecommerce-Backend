package com.shop.order.domain.repo;

import com.shop.order.domain.Entities.Address;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AddressRepository extends JpaRepository<Address, java.util.UUID> {
    java.util.Optional<Address> findByOrderId(java.util.UUID orderId);
}
