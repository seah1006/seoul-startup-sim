package com.seah.startupsim.game;

import com.seah.startupsim.game.GameResponses.State;
import com.seah.startupsim.ranking.RankingRepository;
import com.seah.startupsim.ranking.RankingService;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class WeeklyService {
    record Preview(LocalDate weekStart, LocalDate weekEnd, String areaName, String serviceName, String startQuarter,
            Mission.Definition mission, String background, Map<String, Integer> stats, List<String> focusStats,
            long recordCount, RankingRepository.Entry leader) {}
    record Rankings(LocalDate weekStart, List<RankingRepository.Entry> entries) {}

    private final GameRepository games;
    private final ChallengeCopy copy;
    private final RankingRepository ranking;
    private final WeeklyConditions conditions;
    private final Clock clock;
    private final TransactionTemplate generation;
    private final TransactionTemplate startGame;

    WeeklyService(GameRepository games, ChallengeCopy copy, RankingRepository ranking, WeeklyConditions conditions,
            Clock clock, PlatformTransactionManager transactions) {
        this.games = games;
        this.copy = copy;
        this.ranking = ranking;
        this.conditions = conditions;
        this.clock = clock;
        generation = new TransactionTemplate(transactions);
        generation.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        startGame = new TransactionTemplate(transactions);
    }

    LocalDate currentWeek() {
        return GameRecordRepository.rankingDate(clock.instant()).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    @Scheduled(cron = "0 5 0 * * MON", zone = "Asia/Seoul")
    public void prepareCurrentWeek() {
        ensure(currentWeek());
    }

    void ensure(LocalDate week) {
        if (conditions.exists(week)) return;
        try {
            generation.executeWithoutResult(status -> conditions.generate(week));
        } catch (ConcurrencyFailureException error) {
            // 동시 INSERT의 REPEATABLE READ 승자는 자식 행까지 커밋한다. 없는 경우 실제 실패다.
            if (!conditions.exists(week)) throw error;
        }
    }

    Preview preview() {
        LocalDate week = currentWeek();
        ensure(week);
        var leader = ranking.weeklyEntries(week, 1);
        return games.jdbc().queryForObject("""
                SELECT w.area_name, w.service_name, w.start_quarter, w.mission_code, o.*,
                       (SELECT count(*) FROM game_records r WHERE r.weekly_of = w.week_start) AS record_count
                FROM weekly_challenges w CROSS JOIN LATERAL jsonb_populate_record(NULL::owners, w.challenge_owner_stats) o
                WHERE w.week_start = ?
                """, (row, i) -> {
                    var mission = Mission.parse(row.getString("mission_code"));
                    var stats = new LinkedHashMap<String, Integer>();
                    for (String stat : OwnerCandidates.STATS) stats.put(stat, row.getInt(stat));
                    return new Preview(week, week.plusDays(6), row.getString("area_name"), row.getString("service_name"),
                            row.getString("start_quarter"), new Mission.Definition(mission.name(), mission.title,
                                    mission.description, mission.targetLabel), row.getString("background"), stats,
                            List.of(row.getString("focus_stat_1"), row.getString("focus_stat_2")), row.getLong("record_count"),
                            leader.isEmpty() ? null : leader.getFirst());
                }, week);
    }

    State create(long user, String key, String ownerName, String shopName) {
        ChallengeCopy.validateKey(key);
        LocalDate week = currentWeek();
        ensure(week);
        return startGame.execute(status -> {
            var kind = ChallengeCopy.Source.WEEK;
            var cached = copy.lockAndRead(kind, week, user, key);
            if (cached != null) return cached;
            return copy.create(kind, week, user, key, ChallengeCopy.name(ownerName, "사장님"),
                    ChallengeCopy.name(shopName, "우리 가게"));
        });
    }

    Rankings rankings(LocalDate week, Integer limit) {
        LocalDate current = currentWeek();
        LocalDate target = week == null ? current : week;
        if (target.getDayOfWeek() != DayOfWeek.MONDAY || target.isAfter(current) || target.isBefore(current.minusWeeks(3))) {
            throw GameException.invalid("이번 주부터 최근 4주의 월요일만 조회할 수 있어요.");
        }
        int size = limit == null ? RankingService.DEFAULT_LIMIT : limit;
        if (size < 1 || size > RankingService.MAX_LIMIT) throw GameException.invalid("조회 개수를 확인해 주세요.");
        return new Rankings(target, ranking.weeklyEntries(target, size));
    }
}
