package com.shop.customer.domain.repo;

import com.shop.customer.domain.Entities.Address;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AddressRepository extends JpaRepository<Address, java.util.UUID> {
    java.util.List<Address> findByCustomerIdAndDeletedAtIsNullOrderByDefaultAddressDescCreatedAtAsc(java.util.UUID customerId);
    java.util.Optional<Address> findByIdAndCustomerIdAndDeletedAtIsNull(java.util.UUID id, java.util.UUID customerId);
    long countByCustomerIdAndDeletedAtIsNull(java.util.UUID customerId);
}
