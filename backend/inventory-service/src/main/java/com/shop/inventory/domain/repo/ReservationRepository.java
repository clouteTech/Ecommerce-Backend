package com.shop.inventory.domain.repo;

import com.shop.inventory.domain.Entities.Reservation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface ReservationRepository extends JpaRepository<Reservation, UUID> {
    List<Reservation> findByOrderRef(String orderRef);

    @Query("select r from InventoryReservation r where r.status = 'ACTIVE' and r.expiresAt is not null and r.expiresAt < :now")
    List<Reservation> expired(@Param("now") Instant now);

    long countByStatus(String status);
}
