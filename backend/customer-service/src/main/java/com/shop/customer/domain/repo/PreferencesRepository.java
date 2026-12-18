package com.shop.customer.domain.repo;

import com.shop.customer.domain.Entities.Preferences;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PreferencesRepository extends JpaRepository<Preferences, java.util.UUID> {
    
}
