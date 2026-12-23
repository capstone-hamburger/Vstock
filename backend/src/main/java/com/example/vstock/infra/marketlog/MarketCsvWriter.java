package com.example.vstock.infra.marketlog;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.util.List;
import lombok.extern.slf4j.Slf4j;

/**
 * 시장 검증 CSV 파일 쓰기. 새 파일이면 헤더부터 쓰고, 있으면 이어 쓴다.
 * 쓰기에 실패해도 장 운영에 영향이 없도록 예외를 던지지 않고 로그만 남긴다.
 *
 * <pre>
 * {directory}/{yyyy-MM-dd}/candles.csv
 * {directory}/{yyyy-MM-dd}/persona_stats.csv
 * {directory}/daily_summary.csv
 * </pre>
 */
@Slf4j
public class MarketCsvWriter {

    static final String CANDLES_FILE = "candles.csv";
    static final String PERSONA_STATS_FILE = "persona_stats.csv";
    static final String DAILY_SUMMARY_FILE = "daily_summary.csv";

    static final String CANDLES_HEADER = "minute,open,high,low,close,volume,fill_count";
    static final String PERSONA_STATS_HEADER =
            "minute,persona,buy_orders,sell_orders,bought_quantity,sold_quantity,holding,buy_probability,sell_probability";
    static final String DAILY_SUMMARY_HEADER =
            "date,base_price,close,high,low,volume,fill_count,self_trade_volume,self_trade_ratio";

    private final Path directory;

    public MarketCsvWriter(Path directory) {
        this.directory = directory;
    }

    public void appendCandles(LocalDate date, List<String> rows) {
        append(directory.resolve(date.toString()).resolve(CANDLES_FILE), CANDLES_HEADER, rows);
    }

    public void appendPersonaStats(LocalDate date, List<String> rows) {
        append(directory.resolve(date.toString()).resolve(PERSONA_STATS_FILE), PERSONA_STATS_HEADER, rows);
    }

    public void appendDailySummary(String row) {
        append(directory.resolve(DAILY_SUMMARY_FILE), DAILY_SUMMARY_HEADER, List.of(row));
    }

    private void append(Path file, String header, List<String> rows) {
        if (rows.isEmpty()) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            boolean newFile = !Files.exists(file);
            try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                if (newFile) {
                    writer.write(header);
                    writer.newLine();
                }
                for (String row : rows) {
                    writer.write(row);
                    writer.newLine();
                }
            }
        } catch (IOException | RuntimeException e) {
            log.error("시장 검증 로그 쓰기 실패 file={}", file.toAbsolutePath(), e);
        }
    }
}
