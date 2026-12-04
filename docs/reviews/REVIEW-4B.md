# 코드 리뷰 보고서 (ce28d47..HEAD)

결론: 도전 생성의 초기 조건 스냅샷·멱등성·동시성 제어와 사건 목표 달성 알림의 중복 방지 로직은 견고하나, 엔딩 비교표의 동점 해소 기준 누락(MEDIUM 1건)과 경미한 개선 사항(LOW 3건)이 있다.
등급별 개수: HIGH 0, MEDIUM 1, LOW 3

---

## MEDIUM

### [MEDIUM] frontend/src/components/GameMilestones.tsx:211-222 — 엔딩 비교표에 동점 해소 기준(최고 분기 순이익·매장 수)이 빠져 승패 근거가 불명확함
- **근거**: 백엔드 `ChallengeRecord.compare()`(`backend/src/main/java/com/seah/startupsim/game/ChallengeRecord.java:42-48`)와 `docs/api/API_CONTRACT.md` 7절은 `생존 분기 → 누적 순이익 → 최고 분기 순이익 → 매장 수` 순으로 `WIN | LOSS | TIE`를 판정한다. 그러나 `ChallengeRecord.Reference`·`Comparison` 및 `EndingScreen`의 `원본 vs 나` 표(`GameMilestones.tsx:214-220`)는 `생존`과 `누적 순이익` 2개 행만 표시한다. 두 지표가 같고 최고 분기 순이익이나 매장 수에서 승패가 갈린 경우, 표에는 양쪽 숫자가 동일하게 보이는데 결과 문구만 `'이겼어요'` 또는 `'졌어요'`로 출력되어 사용자가 판정 이유를 알 수 없다.
- **수정 제안**: `ChallengeRecord.Reference`와 `Comparison`에 `bestQuarterProfit`과 `shopCount`를 포함하고, `EndingScreen` 비교표에 `최고 분기 순이익`·`매장 수` 행을 추가(또는 최소한 동점 해소 시 노출)한다.

---

## LOW

### [LOW] frontend/src/pages/Challenge.tsx:31-41 — 입력 이름 변경 후 재시도 시 이전 Idempotency-Key가 유지됨
- **근거**: `ChallengeReceipt`에서 `key.current ??= crypto.randomUUID()`로 생성한 멱등 키를 `ownerName`이나 `shopName` 입력이 바뀔 때 초기화하지 않는다. 4xx 오류 시에는 서버 `challenge_requests`에 저장되지 않아 문제없으나, 응답 유실 후 사용자가 이름을 수정해 재시도하는 경계 상황에서는 최초 요청의 캐시된 응답(이전 이름)이 그대로 반환될 수 있다(추측 포함).
- **수정 제안**: `ownerName` 또는 `shopName` 입력 변경 핸들러에서 `key.current = null`로 초기화해 동일 입력 재시도에만 같은 키를 쓰도록 한다.

### [LOW] backend/src/main/java/com/seah/startupsim/game/EventContextFactory.java:46-50 — `event_area_type` 존재 시 `industryCategory`를 `'FOOD'`로 고정
- **근거**: `CASE WHEN s.event_area_type IS NOT NULL THEN 'FOOD' ELSE i.category END AS category`로 작성되어 있다. 현재 `GameService.shop()`이 `category = 'FOOD'` 업종만 허용하므로 당장은 동일하지만, 향후 비외식 업종이 열리면 `service_industries.category`와 무관하게 `'FOOD'`로 평가될 잠재 결합이 있다.
- **수정 제안**: `shops`에 업종 분류를 별도 스냅샷하거나 `i.category`를 그대로 조회한다.

### [LOW] frontend/src/components/Rankings.tsx:67 — 도전 불가(레거시) 기록에도 '같은 조건으로 도전' 버튼 노출
- **근거**: `Rankings.tsx:67`, `GameMilestones.tsx:225`, `backend/src/main/resources/templates/share/game.html:54`에서 `replayable` 여부와 무관하게 모두 도전 링크를 노출하므로, V15 이전 종료 기록이나 mock 시드 기록을 눌러 `/challenge/:id`로 이동한 뒤에야 도전 불가 안내를 보게 된다.
- **수정 제안**: 필요 시 랭킹/공유 조회 모델에 `replayable`을 포함해 진입 전 버튼을 비활성화하거나, 현재의 진입 후 안내 방식을 의도된 UX로 유지한다.

---

## 확인 완료(이상 없음)
- **도전 조건 재현성 (`ChallengeService.java`, `V15__challenge.sql`, `GameService.java`)**: `games`의 `seed`, `start_quarter`, `last_quarter`, `initial_capital`, `settings`, `mission_code`, `challenge_owner_stats`, `owners` 능력치/집중 능력치, `shops`의 위치/면적/`event_area_type`, `rivals`의 `opened_turn = 0` 초기 경쟁점(`closed_turn` 제외, `ORDER BY id`), `game_data_pins`까지 모두 복사되며, `EventFlowIntegrationTest.challengeReplaysOriginal`에서 라이브 점포·설정 변경 후에도 8분기 결산·사건·엔딩이 동일함을 검증함.
- **권한·상태·동시성·멱등성 (`ChallengeController.java`, `ChallengeService.java`, `ChallengeRecord.java`)**: 진행 중이거나 존재하지 않는 원본은 404 `NOT_FOUND`, 초기 능력치 없는 레거시 기록은 409 `CHALLENGE_UNAVAILABLE`, 미인증 POST는 401로 차단되며, `users ... FOR NO KEY UPDATE` 잠금과 `challenge_requests` PK `(user_id, source_game_id, key)`로 동시·중복 요청을 직렬화·캐시함. `deleted_at` 탈퇴 사용자 닉네임도 `DISPLAY_NICKNAME` 및 `ShareRepository`에서 `'탈퇴한 사장님'`으로 일관 처리됨.
- **사건 선택 목표 달성 알림 (`TurningPointService.java`, `MissionRepository.java`, `GameMilestones.tsx`)**: `EventDsl.ShopCount` 효과가 있을 때만 `MissionRepository.evaluate()`를 호출하고 `WHERE id = ? AND mission_achieved_turn IS NULL` 조건으로 단 한 번만 `Mission.Event`를 반환하며, 같은 멱등 키 재요청 시에만 캐시된 `Chosen` 응답을 재전송하므로 중복 알림이 발생하지 않음.
