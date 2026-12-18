package com.shop.admin.domain.repo;

import com.shop.admin.domain.Entities.AdminProfile;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AdminProfileRepository extends JpaRepository<AdminProfile, java.util.UUID> {
    java.util.Optional<AdminProfile> findByUserIdAndDeletedAtIsNull(java.util.UUID userId);
    java.util.Optional<AdminProfile> findByIdAndDeletedAtIsNull(java.util.UUID id);
    long countByStatusAndDeletedAtIsNull(String status);
    @org.springframework.data.jpa.repository.Query("select p from AdminProfile p where p.deletedAt is null and (:status = '' or p.status = :status) and (:q = '' or lower(p.fullName) like lower(concat('%', :q, '%')) or lower(p.adminCode) like lower(concat('%', :q, '%')))")
    org.springframework.data.domain.Page<AdminProfile> search(@org.springframework.data.repository.query.Param("status") String status, @org.springframework.data.repository.query.Param("q") String q, org.springframework.data.domain.Pageable pageable);
}
