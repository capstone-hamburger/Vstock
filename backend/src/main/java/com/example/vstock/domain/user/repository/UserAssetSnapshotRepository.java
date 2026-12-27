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

    /** 회원별로 date 이전(미포함)의 가장 최근 기록. 대회 시작 직전 거래일의 자산이다. */
    @Query("""
            select s from UserAssetSnapshot s
            where s.snapshotDate = (select max(s2.snapshotDate) from UserAssetSnapshot s2
                                    where s2.user = s.user and s2.snapshotDate < :date)
            """)
    List<UserAssetSnapshot> findLatestBefore(@Param("date") LocalDate date);

    /** 회원별로 date까지(포함)의 가장 최근 기록. 끝난 대회의 마지막 자산이다. */
    @Query("""
            select s from UserAssetSnapshot s
            where s.snapshotDate = (select max(s2.snapshotDate) from UserAssetSnapshot s2
                                    where s2.user = s.user and s2.snapshotDate <= :date)
            """)
    List<UserAssetSnapshot> findLatestUpTo(@Param("date") LocalDate date);

    /** 회원별 기간(양끝 포함) 안의 기록 수. [userId, count] */
    @Query("""
            select s.user.userId, count(s) from UserAssetSnapshot s
            where s.snapshotDate between :from and :to
            group by s.user.userId
            """)
    List<Object[]> countByUserBetween(@Param("from") LocalDate from, @Param("to") LocalDate to);
}
