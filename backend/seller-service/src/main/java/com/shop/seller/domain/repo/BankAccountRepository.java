package com.shop.seller.domain.repo;

import com.shop.seller.domain.Entities.BankAccount;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BankAccountRepository extends JpaRepository<BankAccount, java.util.UUID> {
    java.util.Optional<BankAccount> findBySellerIdAndStatus(java.util.UUID sellerId, String status);
}
