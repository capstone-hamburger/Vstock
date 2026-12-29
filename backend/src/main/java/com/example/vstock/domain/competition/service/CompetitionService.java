package com.example.vstock.domain.competition.service;

import com.example.vstock.domain.competition.dto.CompetitionResponse;
import com.example.vstock.domain.competition.dto.FindCompetitionListResponse;
import com.example.vstock.domain.competition.dto.FindLeaderboardResponse;
import com.example.vstock.domain.competition.dto.LeaderboardEntryResponse;
import com.example.vstock.domain.competition.entity.CompetitionPeriod;
import com.example.vstock.domain.user.entity.User;
import com.example.vstock.domain.user.entity.UserAssetSnapshot;
import com.example.vstock.domain.user.repository.UserAssetSnapshotRepository;
import com.example.vstock.domain.user.repository.UserRepository;
import com.example.vstock.domain.user.service.AssetSnapshotService;
import com.example.vstock.domain.userstock.service.UserStockService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 투자 대회. 대회는 달력으로 정해지고({@link CompetitionPeriod}) 모든 회원이 자동 참가한다.
 * 순위는 저장하지 않고 요청 때 회원 자산과 일별 자산 기록으로 계산한다.
 */
@Service
@RequiredArgsConstructor
public class CompetitionService {

    public static final int DEFAULT_SIZE = 50;
    public static final int MAX_SIZE = 100;
    private static final int COMPARE_SCALE = 12;

    private final UserRepository userRepository;
    private final UserAssetSnapshotRepository snapshotRepository;
    private final AssetSnapshotService assetSnapshotService;
    private final Clock clock;

    /** 오늘 진행 중인 대회. 주기가 짧은 순서다. */
    @Transactional(readOnly = true)
    public FindCompetitionListResponse findCompetitions() {
        LocalDate today = LocalDate.now(clock);
        List<User> users = userRepository.findAll();
        return new FindCompetitionListResponse(Arrays.stream(CompetitionPeriod.values())
                .map(period -> competition(period, period.startOf(today), today, users))
                .toList());
    }

    /**
     * 순위표. 모든 참가자를 한 줄로 세운 상위 size명과, 로그인했으면 본인 줄을 돌려준다.
     * 대회 도중에 가입한 회원도 따로 나누지 않는다. 가입 때 자산(투자 원금)을 기준으로 수익률을 계산하므로,
     * 기존 참가자가 모두 손실이면 방금 가입한 회원(0%)이 1등이 된다.
     *
     * @param userId 비로그인이면 null
     */
    @Transactional(readOnly = true)
    public FindLeaderboardResponse findLeaderboard(String competitionId, Integer size, Long userId) {
        int limit = size == null ? DEFAULT_SIZE : size;
        if (limit < 1 || limit > MAX_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "size는 1 이상 " + MAX_SIZE + " 이하여야 합니다.");
        }
        LocalDate today = LocalDate.now(clock);
        Key key = parse(competitionId, today);
        LocalDate end = key.period().endOf(key.start());
        boolean ended = today.isAfter(end);

        List<User> users = userRepository.findAll();
        CompetitionResponse competition = competition(key.period(), key.start(), today, users);
        List<Standing> standings = standings(users, key.start(), end, ended, today);

        List<LeaderboardEntryResponse> rows = new ArrayList<>();
        LeaderboardEntryResponse me = null;
        int rank = 0;
        for (Standing standing : standings) {
            rank++;
            boolean mine = standing.user().getUserId().equals(userId);
            LeaderboardEntryResponse entry = standing.toEntry(rank, mine);
            if (mine) {
                me = entry;
            }
            if (rows.size() < limit) {
                rows.add(entry);
            }
        }
        return new FindLeaderboardResponse(competition, rows, me);
    }

    /**
     * 참가자별 자산·수익률을 계산해 순위 순서(수익률, 총자산, 가입 순서)로 정렬한다.
     * 기준 자산은 대회 시작 전에 가입했으면 시작 직전 폐장 총자산(없으면 원금), 도중에 가입했으면 원금이다.
     */
    private List<Standing> standings(List<User> users, LocalDate start, LocalDate end, boolean ended, LocalDate today) {
        Map<Long, Long> baseAssets = byUser(snapshotRepository.findLatestBefore(start));
        Map<Long, Long> endAssets = ended ? byUser(snapshotRepository.findLatestUpTo(end)) : Map.of();
        Map<Long, Long> valuations = ended ? Map.of() : assetSnapshotService.findStockValuations();
        Map<Long, Integer> tradingDays = new HashMap<>();
        for (Object[] row : snapshotRepository.countByUserBetween(start, ended ? end : today)) {
            tradingDays.put((Long) row[0], ((Long) row[1]).intValue());
        }

        List<Standing> standings = new ArrayList<>();
        for (User user : users) {
            if (!participates(user, end)) {
                continue;
            }
            Long userId = user.getUserId();
            long baseAsset = joinedOn(user).isBefore(start)
                    ? baseAssets.getOrDefault(userId, user.getInvestment())
                    : user.getInvestment();
            long totalAsset = ended
                    ? endAssets.getOrDefault(userId, baseAsset)
                    : Math.addExact(user.getBalance(), valuations.getOrDefault(userId, 0L));
            standings.add(new Standing(user, totalAsset, baseAsset, tradingDays.getOrDefault(userId, 0)));
        }
        standings.sort(Comparator.comparing(Standing::exactRate, Comparator.reverseOrder())
                .thenComparing(Standing::totalAsset, Comparator.reverseOrder())
                .thenComparing(standing -> standing.user().getUserId()));
        return standings;
    }

    private CompetitionResponse competition(CompetitionPeriod period, LocalDate start, LocalDate today, List<User> users) {
        LocalDate end = period.endOf(start);
        int participants = (int) users.stream().filter(user -> participates(user, end)).count();
        return new CompetitionResponse(period.name() + "-" + start, period, period.getMonths(), period.getLabel(),
                today.isAfter(end) ? "ENDED" : "ACTIVE", start, end, participants);
    }

    /** 대회가 끝나기 전(마지막 날 포함)에 가입했으면 참가자다. */
    private static boolean participates(User user, LocalDate end) {
        return !joinedOn(user).isAfter(end);
    }

    private static LocalDate joinedOn(User user) {
        return user.getCreatedAt() == null ? LocalDate.MIN : user.getCreatedAt().toLocalDate();
    }

    private static Map<Long, Long> byUser(List<UserAssetSnapshot> snapshots) {
        return snapshots.stream().collect(Collectors.toMap(
                snapshot -> snapshot.getUser().getUserId(), UserAssetSnapshot::getTotalAsset, (a, b) -> a));
    }

    /** {@code {주기}-{시작일}}을 읽는다. 형식이 틀리거나, 시작일이 주기와 맞지 않거나, 아직 시작 전이면 404. */
    static Key parse(String competitionId, LocalDate today) {
        int dash = competitionId == null ? -1 : competitionId.indexOf('-');
        try {
            if (dash > 0) {
                CompetitionPeriod period = CompetitionPeriod.valueOf(competitionId.substring(0, dash));
                LocalDate start = LocalDate.parse(competitionId.substring(dash + 1));
                if (period.isStart(start) && !start.isAfter(today)) {
                    return new Key(period, start);
                }
            }
        } catch (IllegalArgumentException | DateTimeParseException e) {
            // 아래에서 404
        }
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "존재하지 않는 대회입니다. competitionId=" + competitionId);
    }

    record Key(CompetitionPeriod period, LocalDate start) { }

    private record Standing(User user, long totalAsset, long baseAsset, int tradingDays) {

        BigDecimal exactRate() {
            return baseAsset <= 0 ? BigDecimal.ZERO
                    : BigDecimal.valueOf(totalAsset - baseAsset).divide(BigDecimal.valueOf(baseAsset), COMPARE_SCALE,
                    RoundingMode.HALF_UP);
        }

        LeaderboardEntryResponse toEntry(int rank, boolean mine) {
            return new LeaderboardEntryResponse(rank, user.getName(), totalAsset, baseAsset,
                    UserStockService.rate(totalAsset - baseAsset, baseAsset), tradingDays, mine);
        }
    }

}
