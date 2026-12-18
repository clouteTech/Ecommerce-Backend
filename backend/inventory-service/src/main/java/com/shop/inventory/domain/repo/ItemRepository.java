package com.shop.inventory.domain.repo;

import com.shop.inventory.domain.Entities.Item;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ItemRepository extends JpaRepository<Item, UUID> {
    Optional<Item> findBySkuAndWarehouseCode(String sku, String warehouseCode);
    List<Item> findBySkuInOrderBySkuAscWarehouseCodeAsc(Collection<String> skus);
    List<Item> findBySellerId(UUID sellerId);
    List<Item> findByProductIdOrderBySkuAscWarehouseCodeAsc(String productId);

    /** Seller (or all when sellerId is null) filtered list. '' means no filter. */
    @Query("select i from InventoryItem i where (:seller is null or i.sellerId = :seller) and (:q = '' or lower(i.sku) like lower(concat('%', :q, '%')) or lower(i.productId) like lower(concat('%', :q, '%')))"
            + " and (:wh = '' or i.warehouseCode = :wh) and (:low = false or (i.quantityOnHand - i.quantityReserved) <= i.lowStockThreshold)")
    Page<Item> search(@Param("seller") UUID seller, @Param("q") String q, @Param("wh") String wh, @Param("low") boolean low, Pageable pageable);

    @Query("select distinct i.warehouseCode from InventoryItem i where (:seller is null or i.sellerId = :seller) order by i.warehouseCode")
    List<String> warehouses(@Param("seller") UUID seller);

    /** Concurrency-safe reserve: only succeeds while enough stock is still available. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update InventoryItem i set i.quantityReserved = i.quantityReserved + :qty, i.updatedAt = CURRENT_TIMESTAMP where i.id = :id and i.quantityOnHand - i.quantityReserved >= :qty")
    int reserve(@Param("id") UUID id, @Param("qty") int qty);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update InventoryItem i set i.quantityReserved = i.quantityReserved - :qty, i.updatedAt = CURRENT_TIMESTAMP where i.id = :id and i.quantityReserved >= :qty")
    int release(@Param("id") UUID id, @Param("qty") int qty);

    /** Goods leave the warehouse: both on-hand and reserved shrink. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update InventoryItem i set i.quantityReserved = i.quantityReserved - :qty, i.quantityOnHand = i.quantityOnHand - :qty, i.updatedAt = CURRENT_TIMESTAMP where i.id = :id and i.quantityReserved >= :qty")
    int ship(@Param("id") UUID id, @Param("qty") int qty);

    /** Receipt, return or manual adjustment; a negative delta may never cut into reserved stock. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update InventoryItem i set i.quantityOnHand = i.quantityOnHand + :delta, i.updatedAt = CURRENT_TIMESTAMP where i.id = :id and i.quantityOnHand + :delta >= i.quantityReserved")
    int adjust(@Param("id") UUID id, @Param("delta") int delta);

    @Query("select count(i) from InventoryItem i where (:seller is null or i.sellerId = :seller) and (i.quantityOnHand - i.quantityReserved) <= i.lowStockThreshold")
    long countLow(@Param("seller") UUID seller);

    @Query("select coalesce(sum(i.quantityOnHand),0), coalesce(sum(i.quantityReserved),0), count(i) from InventoryItem i where (:seller is null or i.sellerId = :seller)")
    List<Object[]> totals(@Param("seller") UUID seller);

    @Query("select count(i) from InventoryItem i where (:seller is null or i.sellerId = :seller) and (i.quantityOnHand - i.quantityReserved) <= 0")
    long countOut(@Param("seller") UUID seller);
}
