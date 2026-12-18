package com.shop.settlement.domain.repo;

import com.shop.settlement.domain.Entities.Rule;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RuleRepository extends JpaRepository<Rule, java.util.UUID> {
    java.util.Optional<Rule> findByScopeTypeAndScopeValueAndStatus(String type, String value, String status);
    java.util.Optional<Rule> findFirstByScopeTypeAndStatus(String type, String status);
    java.util.List<Rule> findAllByOrderByCreatedAtDesc();
}
