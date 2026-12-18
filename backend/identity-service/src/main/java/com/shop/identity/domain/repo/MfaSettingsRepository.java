package com.shop.identity.domain.repo;

import com.shop.identity.domain.Entities.MfaSettings;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MfaSettingsRepository extends JpaRepository<MfaSettings, UUID> {

}

