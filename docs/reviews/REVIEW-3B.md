결론: 큰 결함 없이 전반적으로 일관되게 수정되었으나, `STORY` 전환점 정의에서 상권 DATA 치환 토큰 차단이 빠진 검증 누락이 1건 있다. (HIGH 0, MEDIUM 1, LOW 2)

## MEDIUM

### [MEDIUM] backend/src/main/java/com/seah/startupsim/game/EventDefinitionValidator.java:234-240, 261-263 — `STORY` 전환점에서 `{area.*}` DATA 치환 토큰이 차단되지 않음
- **근거**: `EventDefinitionValidator.tokens()`(307-310행)는 `EventText.withoutTokens()`를 호출하므로 `{shopName}` 등 일반 토큰뿐 아니라 `DATA_TOKEN`(`{area.quarterLabel}`, `{area.salesChangePct}`, `{area.storeChange}`, `{area.openings}`, `{area.closings}`, `{area.floatingPopChangePct}`)까지 모두 허용된 토큰으로 간주해 제거한다. 이 때문에 `reaction()`(303행)과 `moment()`(318, 325, 327행)에는 `dataTokens(..., null)`을 추가해 `{area.*}` 사용을 막았지만, `turningPoint()`에서는 `source.equals("DATA")`일 때만 `dataTokens(..., variables)`를 검사하고 `STORY`(기본값 포함, `MAJOR`/`MINOR` 모두) 분기에서는 `dataTokens(..., null)`을 호출하지 않는다. 결과적으로 `STORY` 전환점의 `title`, `description`, `options[*].{label, successText, failText}`에 `{area.*}`를 넣어도 검증을 통과하며, 런타임(`EventEngine.freeze`)에서 출처 표기(`dataNote`) 없이 값이 치환되거나 결측 시 `"자료 없음"`이 노출될 수 있다.
- **수정 제안**: `turningPoint()`에서 `source.equals("DATA")`가 아닌 `else` 분기에도 `title`, `description`, 및 각 선택지의 `label`, `successText`, `failText`에 대해 `dataTokens(..., null)`을 호출하도록 보완한다.

## LOW

### [LOW] backend/src/main/resources/db/migration/V14_3__review2_fixes.sql:28 — `flyway_schema_history.installed_on` 타임존 가정에 의존하는 백필 조건
- **근거**: `flyway_schema_history.installed_on`은 `timestamp without time zone` 컬럼으로 `V14` 실행 당시 DB 세션의 `TimeZone` 기준 시각이 저장된다. `V14_3`의 `h.installed_on AT TIME ZONE current_setting('TimeZone')`은 `V14`와 `V14_3`이 동일한 세션 `TimeZone`에서 실행된다고 가정한다. 만약 배포·마이그레이션 환경 변경 등으로 두 마이그레이션의 세션 `TimeZone`이 다르면(예: `UTC` vs `Asia/Seoul`), `V14` 설치 직전·직후 9시간 구간에 종료된 `game_records`의 `mission_code`가 잘못 `NULL`로 지워지거나 남을 수 있다. (단일 타임존 환경에서는 문제없이 동작하며, 신규 DB에서는 `game_records`가 비어 있어 영향이 없다.)
- **수정 제안**: 운영 DB의 `TimeZone`이 고정되어 있는지 확인하거나, 이미 `V14`가 실행된 환경이라면 `flyway_schema_history`의 `installed_on` 기준 타임존을 명시(예: `'Asia/Seoul'` 또는 `'UTC'`)해 비교하는 편이 안전하다.

### [LOW] backend/src/main/java/com/seah/startupsim/game/TurningPointService.java:87-89 — 사건으로 `SECOND_SHOP` 달성 시 축하 배너 이벤트(`missionEvent`) 부재
- **근거**: `AdvanceService.advance()`에서 목표를 달성하면 `QuarterOutcome.missionEvent`를 내려 주어 결과 화면(`ResultCard`)에 `목표 달성` 배너를 표시한다. 반면 `TurningPointService.choose()`에서 `SHOP_COUNT` 효과로 `SECOND_SHOP`을 달성하면 `MissionRepository.evaluate()`로 `mission_achieved_turn`을 기록하고 `Chosen.game.mission`에는 즉시 반영되지만(`API_CONTRACT.md` 434행 계약 충족), `Chosen` 응답에는 `missionEvent`가 없어 전환점 결과 화면에서는 달성 배너 없이 `운영 계획으로` 복귀한 뒤 진행 바의 `달성` 표기로만 확인된다.
- **수정 제안**: 현재 `API_CONTRACT.md` 계약과는 일치하므로 기능 결함은 아니지만, 다른 목표들과 UX를 맞추려면 `Chosen` 또는 전환점 결과 UI에서 목표 달성 여부를 안내하는 것을 고려할 수 있다.

## 확인 내역
- 백엔드 테스트: `EndingIntegrationTest`, `EventFlowIntegrationTest`, `MinorEventContentTest` 실행 통과 (`./gradlew test ... --offline`).
- 프론트엔드 타입 체크: `tsc --noEmit` 통과 (오류 0건).
- 경계·동시성·격리 점검: `TurningPointService.choose()`는 `games.game(..., lock = true)`(`SELECT ... FOR UPDATE`)와 멱등 키 캐시로 동시 요청을 직렬화하며, `SECOND_SHOP` 달성 후 즉시 매각(`SOLD`) 및 파산(`CLOSED`) 시 `game_records`에 달성 여부와 `achievedTurn`이 유지됨을 확인했다. `mission_code IS NULL`인 구 기록은 `GameRecordRepository.summary`, `RankingRepository.entries`, `ShareRepository.ending`, `share/game.html`, `Rankings.tsx`, `GameMilestones.tsx` 모두에서 "미달성"으로 거짓 표시하지 않음을 확인했다.
