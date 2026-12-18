package com.shop.identity.domain.repo;

import com.shop.identity.domain.Entities.Session;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SessionRepository extends JpaRepository<Session, UUID> {
    Optional<Session> findByRefreshTokenHash(String hash);
    Optional<Session> findByPreviousTokenHash(String hash);
    List<Session> findByUserIdAndRevokedAtIsNullAndExpiresAtAfter(UUID userId, Instant now);
}

