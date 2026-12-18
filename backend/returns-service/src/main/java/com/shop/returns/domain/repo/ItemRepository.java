package com.shop.returns.domain.repo;

import com.shop.returns.domain.Entities.Item;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ItemRepository extends JpaRepository<Item, java.util.UUID> {
    java.util.List<Item> findByReturnId(java.util.UUID id);
    java.util.List<Item> findByReturnIdIn(java.util.Collection<java.util.UUID> ids);
    @org.springframework.data.jpa.repository.Query("select coalesce(sum(i.quantity),0) from ReturnItem i join ReturnRequest r on r.id = i.returnId where i.orderItemId = :oi and r.status not in ('REJECTED','CANCELLED','CLOSED')")
    long committedQty(@org.springframework.data.repository.query.Param("oi") java.util.UUID orderItemId);
}
