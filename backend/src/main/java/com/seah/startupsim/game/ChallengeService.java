package com.seah.startupsim.game;

import com.seah.startupsim.game.GameResponses.State;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 원본의 시작 시점 입력만 복사한다. 현재 상권 자료·설정이나 진행 이력은 읽지 않는다. */
@Service
public class ChallengeService {
    private final GameRepository games;
    private final ChallengeCopy copy;

    public ChallengeService(GameRepository games, ChallengeCopy copy) {
        this.games = games;
        this.copy = copy;
    }

    public ChallengeRecord.Preview preview(long source) {
        return ChallengeRecord.required(games.jdbc(), source);
    }

    @Transactional
    public State create(long source, long user, String key, String ownerName, String shopName) {
        var kind = ChallengeCopy.Source.GAME;
        var cached = copy.lockAndRead(kind, source, user, key);
        if (cached != null) return cached;
        var original = preview(source);
        if (!original.replayable()) {
            throw new GameException(409, "CHALLENGE_UNAVAILABLE", "창업 당시 능력치가 없는 기록입니다.");
        }
        return copy.create(kind, source, user, key, ChallengeCopy.name(ownerName, original.challenge().ownerName()),
                ChallengeCopy.name(shopName, original.challenge().shopName()));
    }
}
