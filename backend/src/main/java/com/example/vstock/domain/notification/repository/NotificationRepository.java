package com.example.vstock.domain.notification.repository;

import com.example.vstock.domain.notification.entity.Notification;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

    /** 회원의 최근 알림 20개 (최신순). */
    List<Notification> findTop20ByUserIdOrderByNotificationIdDesc(Long userId);

    long countByUserId(Long userId);

    /** 회원의 알림 중 upTo 이하(읽은 것)를 지운다. 읽는 사이에 새로 온 알림은 남는다. */
    @Modifying
    @Query("delete from Notification n where n.userId = :userId and n.notificationId <= :upTo")
    int deleteByUserIdUpTo(@Param("userId") Long userId, @Param("upTo") Long upTo);
}
