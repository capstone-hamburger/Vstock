package com.example.vstock.domain.market.repository;

import com.example.vstock.domain.market.entity.MarketHoursSetting;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MarketHoursSettingRepository extends JpaRepository<MarketHoursSetting, Long> {
}
