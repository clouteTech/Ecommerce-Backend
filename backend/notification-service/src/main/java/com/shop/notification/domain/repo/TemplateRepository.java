package com.shop.notification.domain.repo;

import com.shop.notification.domain.Entities.Template;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TemplateRepository extends JpaRepository<Template, java.util.UUID> {
    java.util.Optional<Template> findByCodeAndChannelAndStatus(String code, String channel, String status);
    java.util.List<Template> findAllByOrderByCodeAscChannelAsc();
    java.util.Optional<Template> findByCodeAndChannel(String code, String channel);
}
