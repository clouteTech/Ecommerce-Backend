package com.shop.inventory.domain.repo;

import com.shop.inventory.domain.WarehouseLocation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WarehouseLocationRepository extends JpaRepository<WarehouseLocation, UUID> {
    Optional<WarehouseLocation> findByWarehouseCode(String warehouseCode);
    List<WarehouseLocation> findByWarehouseCodeIn(Collection<String> codes);
    List<WarehouseLocation> findAllByOrderByWarehouseCodeAsc();

    /** Registers an unknown code without a location; a no-op when it exists (safe under concurrent stock receipts). */
    @Modifying @Transactional
    @Query(value = "insert into warehouse_locations (warehouse_code) values (:code) on conflict (warehouse_code) do nothing", nativeQuery = true)
    int registerIfAbsent(@Param("code") String code);
}
