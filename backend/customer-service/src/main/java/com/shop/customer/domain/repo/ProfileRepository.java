package com.shop.customer.domain.repo;

import com.shop.customer.domain.Entities.Profile;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProfileRepository extends JpaRepository<Profile, java.util.UUID> {
    java.util.Optional<Profile> findByUserId(java.util.UUID userId);
    @org.springframework.data.jpa.repository.Query("select p from CustomerProfile p where (:status = '' or p.status = :status) and (:q = '' or lower(p.fullName) like lower(concat('%', :q, '%')) or p.phone like concat('%', :q, '%'))")
    org.springframework.data.domain.Page<Profile> search(@org.springframework.data.repository.query.Param("status") String status, @org.springframework.data.repository.query.Param("q") String q, org.springframework.data.domain.Pageable pageable);
    long countByStatus(String status);
}
