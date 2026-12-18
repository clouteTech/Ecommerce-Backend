package com.shop.notification.domain.repo;

import com.shop.notification.domain.Entities.Notification;
import org.springframework.data.jpa.repository.JpaRepository;

public interface NotificationRepository extends JpaRepository<Notification, java.util.UUID> {
    boolean existsByDedupeKey(String key);
    @org.springframework.data.jpa.repository.Query("select n from Notification n where n.channel = 'IN_APP' and (n.userId = :uid or (:admin = true and n.audience = 'ADMINS')) and (:unread = false or n.readAt is null) order by n.createdAt desc")
    org.springframework.data.domain.Page<Notification> inbox(@org.springframework.data.repository.query.Param("uid") java.util.UUID uid, @org.springframework.data.repository.query.Param("admin") boolean admin, @org.springframework.data.repository.query.Param("unread") boolean unread, org.springframework.data.domain.Pageable p);
    @org.springframework.data.jpa.repository.Query("select count(n) from Notification n where n.channel = 'IN_APP' and n.readAt is null and (n.userId = :uid or (:admin = true and n.audience = 'ADMINS'))")
    long unread(@org.springframework.data.repository.query.Param("uid") java.util.UUID uid, @org.springframework.data.repository.query.Param("admin") boolean admin);
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update Notification n set n.readAt = CURRENT_TIMESTAMP, n.status = 'READ' where n.channel = 'IN_APP' and n.readAt is null and (n.userId = :uid or (:admin = true and n.audience = 'ADMINS'))")
    int readAll(@org.springframework.data.repository.query.Param("uid") java.util.UUID uid, @org.springframework.data.repository.query.Param("admin") boolean admin);
    @org.springframework.data.jpa.repository.Query("select n from Notification n where (:channel = '' or n.channel = :channel) and (:status = '' or n.status = :status) order by n.createdAt desc")
    org.springframework.data.domain.Page<Notification> history(@org.springframework.data.repository.query.Param("channel") String channel, @org.springframework.data.repository.query.Param("status") String status, org.springframework.data.domain.Pageable p);
    long countByChannelAndStatus(String channel, String status);
}
