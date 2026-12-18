package com.shop.returns.domain.repo;

import com.shop.returns.domain.Entities.History;
import org.springframework.data.jpa.repository.JpaRepository;

public interface HistoryRepository extends JpaRepository<History, java.util.UUID> {
    java.util.List<History> findByReturnIdOrderByCreatedAtAsc(java.util.UUID id);
}
