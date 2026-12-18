package com.shop.payment.domain.repo;

import com.shop.payment.domain.Entities.Txn;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TxnRepository extends JpaRepository<Txn, java.util.UUID> {
    java.util.Optional<Txn> findByProviderTxnId(String id);
    java.util.List<Txn> findByPaymentIdOrderByCreatedAtAsc(java.util.UUID paymentId);
}
