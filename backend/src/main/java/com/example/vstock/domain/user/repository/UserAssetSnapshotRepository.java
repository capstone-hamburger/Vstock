package com.example.vstock.domain.user.repository;

import com.example.vstock.domain.user.entity.UserAssetSnapshot;
import java.time.LocalDate;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserAssetSnapshotRepository extends JpaRepository<UserAssetSnapshot, Long> {

    List<UserAssetSnapshot> findAllBySnapshotDate(LocalDate snapshotDate);

    /** from 이후(포함)의 기록을 날짜 오름차순으로. */
    @Query("""
            select s from UserAssetSnapshot s
            where s.user.userId = :userId and s.snapshotDate >= :from
            order by s.snapshotDate asc
            """)
    List<UserAssetSnapshot> findHistory(@Param("userId") Long userId, @Param("from") LocalDate from);
}
