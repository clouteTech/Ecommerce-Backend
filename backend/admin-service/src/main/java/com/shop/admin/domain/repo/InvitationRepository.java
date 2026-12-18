package com.shop.admin.domain.repo;

import com.shop.admin.domain.Entities.Invitation;
import org.springframework.data.jpa.repository.JpaRepository;

public interface InvitationRepository extends JpaRepository<Invitation, java.util.UUID> {
    java.util.Optional<Invitation> findByTokenHash(String tokenHash);
    java.util.Optional<Invitation> findByAdminIdAndStatus(java.util.UUID adminId, String status);
    java.util.List<Invitation> findByAdminIdOrderByCreatedAtDesc(java.util.UUID adminId);
    long countByStatus(String status);
}
