package com.shop.shipping.delivery.repo;

import com.shop.shipping.delivery.domain.DeliveryEntities.*;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DeliveryHolidayRepository extends JpaRepository<DeliveryHoliday, UUID> {
    @Query("select h from DeliveryHoliday h where h.active = true and h.holidayDate between :from and :to and (h.state is null or lower(h.state) in :states)")
    List<DeliveryHoliday> applicable(@Param("from") LocalDate from, @Param("to") LocalDate to, @Param("states") Collection<String> lowerCaseStates);
    List<DeliveryHoliday> findByHolidayDateGreaterThanEqualOrderByHolidayDateAsc(LocalDate from);
}
