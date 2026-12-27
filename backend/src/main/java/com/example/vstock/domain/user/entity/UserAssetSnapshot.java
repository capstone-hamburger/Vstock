package com.example.vstock.domain.user.entity;

import com.example.vstock.global.common.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 회원의 거래일별 자산. 폐장할 때 그날 종가로 계산해 저장한다. */
@Getter
@Entity
@Table(
        name = "user_asset_snapshots",
        uniqueConstraints = @UniqueConstraint(name = "uk_user_asset_snapshots_user_id_snapshot_date",
                columnNames = {"user_id", "snapshot_date"})
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class UserAssetSnapshot extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long userAssetSnapshotId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(nullable = false)
    private LocalDate snapshotDate;

    @Column(nullable = false)
    private Long balance;

    @Column(nullable = false)
    private Long stockValuation;

    @Column(nullable = false)
    private Long totalAsset;

    @Column(nullable = false)
    private Long investment;

    public UserAssetSnapshot(User user, LocalDate snapshotDate, long balance, long stockValuation, long investment) {
        this.user = user;
        this.snapshotDate = snapshotDate;
        update(balance, stockValuation, investment);
    }

    /** 같은 날 다시 기록하면(재시작 후 다시 폐장 등) 값을 덮어쓴다. */
    public void update(long balance, long stockValuation, long investment) {
        this.balance = balance;
        this.stockValuation = stockValuation;
        this.totalAsset = Math.addExact(balance, stockValuation);
        this.investment = investment;
    }
}
