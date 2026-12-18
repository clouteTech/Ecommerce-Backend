package com.shop.order.domain.repo;

import com.shop.order.domain.Entities.Item;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ItemRepository extends JpaRepository<Item, java.util.UUID> {
    java.util.List<Item> findByOrderIdOrderBySkuAsc(java.util.UUID orderId);
    @org.springframework.data.jpa.repository.Query(value = "select count(*) from order_items i join orders o on o.id = i.order_id join seller_fulfilment_items fi on fi.order_item_id = i.id join seller_fulfilment_orders f on f.id = fi.fulfilment_id where o.user_id = :uid and i.product_id = :pid and f.status = 'DELIVERED'", nativeQuery = true)
    long deliveredCount(@org.springframework.data.repository.query.Param("uid") java.util.UUID uid, @org.springframework.data.repository.query.Param("pid") String pid);
    java.util.List<Item> findByOrderIdIn(java.util.Collection<java.util.UUID> ids);
}
