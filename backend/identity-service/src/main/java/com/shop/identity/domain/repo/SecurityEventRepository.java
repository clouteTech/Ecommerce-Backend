package com.shop.identity.domain.repo;

import com.shop.identity.domain.Entities.SecurityEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SecurityEventRepository extends JpaRepository<SecurityEvent, UUID> {
    List<SecurityEvent> findTop200ByCreatedAtAfterOrderByCreatedAtAsc(Instant after);

}

