package com.shop.identity.domain.repo;

import com.shop.identity.domain.Entities.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<User, UUID> {
    /** Empty string = "no filter" (avoids untyped-null binding problems). {@code q} must already be lower-case with % wildcards. */
    @org.springframework.data.jpa.repository.Query("select u from User u where u.deletedAt is null and (:type = '' or u.userType = :type) and (:status = '' or u.status = :status) and (lower(u.username) like :q or lower(u.email) like :q)")
    org.springframework.data.domain.Page<User> search(@org.springframework.data.repository.query.Param("type") String type,
                                                      @org.springframework.data.repository.query.Param("status") String status,
                                                      @org.springframework.data.repository.query.Param("q") String q,
                                                      org.springframework.data.domain.Pageable pageable);
    Optional<User> findByEmailIgnoreCaseAndDeletedAtIsNull(String email);
    Optional<User> findByUsernameIgnoreCaseAndDeletedAtIsNull(String username);
    boolean existsByEmailIgnoreCase(String email);
    boolean existsByUsernameIgnoreCase(String username);
    boolean existsByPhone(String phone);
}

