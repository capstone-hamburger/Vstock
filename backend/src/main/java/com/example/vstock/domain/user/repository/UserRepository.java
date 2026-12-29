package com.example.vstock.domain.user.repository;

import com.example.vstock.domain.user.entity.User;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, Long> {

    /** 모든 회원 ID. 전체 알림을 보낼 때 쓴다. */
    @Query("select u.userId from User u")
    List<Long> findAllUserIds();

    Optional<User> findByEmail(String email);

    boolean existsByEmail(String email);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.userId = :userId")
    Optional<User> findByUserIdForUpdate(@Param("userId") Long userId);

    /** 회원 ID 오름차순으로 잠근다. 여러 회원을 잠그는 곳은 모두 이 순서를 따른다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.userId in :userIds order by u.userId asc")
    List<User> findAllByUserIdsForUpdate(@Param("userIds") Collection<Long> userIds);
}
