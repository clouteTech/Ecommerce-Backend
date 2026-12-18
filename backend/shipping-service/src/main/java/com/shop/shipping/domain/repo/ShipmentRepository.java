package com.shop.shipping.domain.repo;

import com.shop.shipping.domain.Entities.Shipment;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ShipmentRepository extends JpaRepository<Shipment, java.util.UUID> {
    java.util.Optional<Shipment> findByFulfilmentId(java.util.UUID fid);
    java.util.List<Shipment> findByOrderIdOrderByCreatedAtAsc(java.util.UUID orderId);
    org.springframework.data.domain.Page<Shipment> findBySellerIdOrderByCreatedAtDesc(String sellerId, org.springframework.data.domain.Pageable p);
    @org.springframework.data.jpa.repository.Query("select s from Shipment s where (:status = '' or s.status = :status) and (:seller = '' or s.sellerId = :seller) and (:q = '' or lower(s.trackingNumber) like lower(concat('%', :q, '%')) or lower(s.orderNumber) like lower(concat('%', :q, '%')))")
    org.springframework.data.domain.Page<Shipment> search(@org.springframework.data.repository.query.Param("status") String status, @org.springframework.data.repository.query.Param("seller") String seller, @org.springframework.data.repository.query.Param("q") String q, org.springframework.data.domain.Pageable p);
    long countByStatus(String status);
    java.util.Optional<Shipment> findByTrackingNumber(String t);
}
