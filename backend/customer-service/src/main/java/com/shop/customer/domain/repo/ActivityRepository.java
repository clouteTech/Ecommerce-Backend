package com.shop.customer.domain.repo;

import com.shop.customer.domain.Entities.Activity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ActivityRepository extends JpaRepository<Activity, java.util.UUID> {
    Page<Activity> findByCustomerIdOrderByCreatedAtDesc(java.util.UUID customerId, Pageable pageable);
}
