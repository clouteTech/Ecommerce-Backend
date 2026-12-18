package com.shop.order.domain.repo;

import com.shop.order.domain.Entities.Order;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OrderRepository extends JpaRepository<Order, java.util.UUID> {
    java.util.Optional<Order> findByCheckoutId(java.util.UUID checkoutId);
    java.util.Optional<Order> findByIdAndUserId(java.util.UUID id, java.util.UUID userId);
    org.springframework.data.domain.Page<Order> findByUserIdOrderByCreatedAtDesc(java.util.UUID userId, org.springframework.data.domain.Pageable p);
    java.util.List<Order> findByStatusAndCreatedAtBefore(String status, java.time.Instant t);
    @org.springframework.data.jpa.repository.Query("select o from CustomerOrder o where (:status = '' or o.status = :status) and (:q = '' or lower(o.orderNumber) like lower(concat('%', :q, '%')))")
    org.springframework.data.domain.Page<Order> search(@org.springframework.data.repository.query.Param("status") String status, @org.springframework.data.repository.query.Param("q") String q, org.springframework.data.domain.Pageable p);
    long countByStatus(String status);
    @org.springframework.data.jpa.repository.Query("select coalesce(sum(o.total),0) from CustomerOrder o where o.status not in ('CANCELLED','PENDING_PAYMENT')")
    java.math.BigDecimal revenue();
    @org.springframework.data.jpa.repository.Query(value = "select cast(created_at as date) d, count(*) n, coalesce(sum(total),0) s from orders where created_at >= :from and status not in ('CANCELLED','PENDING_PAYMENT') group by 1 order by 1", nativeQuery = true)
    java.util.List<Object[]> daily(@org.springframework.data.repository.query.Param("from") java.time.Instant from);
}
