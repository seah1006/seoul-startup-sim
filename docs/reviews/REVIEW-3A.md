# REVIEW-3A: TASK-011 (REVIEW-2 지적 수정) 1단계 규칙 리뷰

**결론: P0 없음. 합쳐도 되지만, 관리자 저장 때 tier/source 기본값이 검증과 저장에서 다르게 처리되는 문제(P1)와 "목표 없음" 표시 경로에 테스트가 없는 문제(P1)는 고치고 합치는 것을 권장합니다.**

| 등급 | 개수 |
|---|---|
| P0 | 0 |
| P1 | 2 |
| P2 | 9 |

- 범위: `git diff c9e4bf9..HEAD` (19개 파일, 커밋 11674c8 49a8d23 ccc4b2c 36021f0 bd6e329 f245745). 지시서 `docs/tasks/TASK-011.md`(미커밋)는 참고만 했습니다.
- 기준: `docs/REVIEW_GUIDE.md`, `docs/reviews/REVIEW-2.md`·`REVIEW-2A.md`, `docs/api/API_CONTRACT.md`, `docs/DESIGN.md`.
- 테스트는 실행하지 않았습니다(메인에서 백엔드 252개 통과 확인). 코드와 SQL을 읽고 판단했습니다.

## 절대 규칙 점검 (P0 없음)
- **Flyway**: diff에서 마이그레이션 변경은 새 파일 `V14_3__review2_fixes.sql` 하나뿐입니다. V1~V14_2는 바뀌지 않았고 버전 순서도 맞습니다.
- **재현성**: 골든 파일(`backend/src/test/resources`)은 diff에 없습니다. 새 `EventRandom` 사용도 없습니다. `TurningPointService.choose`에 추가된 목표 판정(87-89행)은 SQL 조회와 조건부 UPDATE뿐이라 난수를 쓰지 않습니다.
- **동시성·멱등**: `choose`는 `games.game(gameId, userId, true)`로 행을 잠근 뒤(68행) 멱등 캐시를 먼저 확인합니다(69-72행). 판정은 캐시 확인 뒤에만 돌고, `UPDATE ... AND mission_achieved_turn IS NULL`(MissionRepository.java:32)이라 두 번 반영되지 않습니다. `achievedTurn`은 `pending.turn()`이고, 이 값은 EventEngine.java:108에서 `context.turn()`, 즉 `outcome.turn()`과 같은 0 기반 정산 분기입니다.
- **V14_3 SQL 안전성**: `game_records.mission_code`에는 V14에서 CHECK 제약을 걸지 않았습니다(CHECK는 `games.mission_code`에만 있음). 그래서 `DROP NOT NULL`·`DROP DEFAULT`와 충돌하지 않습니다. 새 기록은 `GameRecordRepository.insert`가 `g.mission_code`(NOT NULL)를 항상 넣으므로 DEFAULT를 없애도 null이 생기지 않습니다. 랭킹 정렬 SQL(RankingBatch.java:60)은 mission 열을 쓰지 않습니다. 이 열을 읽는 곳은 랭킹·공유·요약 세 곳이고 모두 null을 처리합니다(`Mission.recordedTitle`, `MissionRepository.ending`). 새 DB에서는 V14 이력 행이 이미 있고 `game_records`가 비어 있어 UPDATE가 아무것도 바꾸지 않습니다. 기존 DB도 기록이 0건이면 같습니다.
- 비밀값, 실제 상호, 권한 변경은 없습니다.

## 지시서 항목별 해결 여부
| # | 항목 | 판정 | 근거 |
|---|---|---|---|
| 1 | 외상 문구·금액 | 해결 | V14_3 2-10행에서 설명의 "80만 원"을 빼고, 2번 라벨 "절반만"을 "일부만"으로 바꿈. 학생·우천 할인율은 그대로 두고 이유를 EVENT_BALANCE_REPORT에 적음. V14_1 헤더의 실제 범위도 보고서에 한 줄로 적음 |
| 2 | 공짜 선택지 2건 | 해결 | 회식 3번에 인맥 -1, 단골 집중에 현금 -12.5만(기존 MINOR 최소 현금액). 재측정 결과 변동 ±0.46%p 이내 (수치는 보고서 기준이며 직접 재실행하지는 않음) |
| 3 | 2호점 판정 시점 | 해결 | TurningPointService.java:87-89. 매각 테스트(`openingSecondShopCountsBeforeImmediateSale`)와 폐업 테스트(`branchAchievementSurvivesClosure`)가 `mission_achieved_turn = 3`을 확인. 수정 전 코드라면 두 테스트 모두 실패함 |
| 4 | V14 이전 기록 | 해결(표시 경로 테스트는 없음 → P1-2) | V14_3 24-30행, 랭킹·공유·엔딩의 null 처리, 계약과 타입 갱신 |
| 5 | 목 데이터 | 해결 | AREA_TOP3 target 5, 라벨이 `Mission.label`과 같아짐, 창업 직후 사건 대기 제거, 테스트 추가 |
| 6 | 관리자 검증 | 대부분 해결(기본값 우회 → P1-1) | Validator 230-286, 300-327행. 시드 DATA 9개 통과는 `everyMinorDefinitionPassesValidator`와 `hasSize(9)`로 확인 |
| 7 | 테스트 | 부분 해결 | `/api/missions`, 잘못된 missionCode 400, 매각·폐업 판정, 검증 규칙, 마이그레이션 3가지 경우는 있음. null 목표를 보여 주는 랭킹·공유·요약 응답과 화면 테스트는 없음 |

## P1

[P1] backend/src/main/java/com/seah/startupsim/game/EventDefinitionValidator.java:230-231 (+ EventDefinitionRepository.java:182-183) — `tier`/`source`를 빼고 저장하면 DATA 규칙을 건너뛰지만 DB에는 DATA가 그대로 남음
  근거: 검증기는 키가 없으면 `tier="MAJOR"`, `source="STORY"`로 보고 DATA 규칙을 적용하지 않습니다(230-231행). 반면 저장하는 `updateTurningPoint`는 키가 없으면 DB의 기존 값을 유지합니다(`data.has("source") ? ... : raw(...).get("source")`, 182-183행). 예를 들어 관리자가 기존 MD_* 사건 JSON에서 `"source"` 줄을 지우고 `"tier":"MAJOR"`로 바꾸거나 조건에서 `area.*`를 빼면, 저장은 성공하고 DB에는 MAJOR+DATA나 상권 비교가 없는 DATA가 남습니다. 이 행은 다음 로드에서 `validator::turningPoint`에 걸려 조용히 빠집니다(EventDefinitionRepository.java:216-219, LOG.error만 남음). 관리자에게는 "저장됨"으로 보이지만 게임에서는 사건이 사라집니다. 지시서 6의 "위반 시 저장 거절"을 이 경로로 우회할 수 있습니다.
  제안: `AdminEventService.save`에서 검증 전에 빠진 `tier`/`source`를 기존 정의 값으로 채우세요(`existing(kind,id).data()`에서 복사). 아니면 관리자 저장에서는 두 키를 필수로 하세요. 회귀 테스트: 기존 DATA 정의에서 `source`를 지우고 `tier`를 MAJOR로 바꿔 저장하면 거절되는지 확인합니다.

[P1] backend/src/main/java/com/seah/startupsim/ranking/RankingRepository.java:39, web/ShareRepository.java:30, templates/share/game.html:35, frontend/src/components/Rankings.tsx:54-64, frontend/src/components/GameMilestones.tsx:181 — "목표 없음"을 보여 주는 경로에 테스트가 없음
  근거: `MinorEventContentTest.upgradesOnlyRecordsEndedBeforeMissions`는 DB 열이 NULL인지만 확인합니다. 백엔드와 프론트 테스트를 모두 찾아봐도 `missionTitle`, `목표 없음`, `recordedTitle`, 공유 페이지 렌더링을 확인하는 테스트가 없습니다. null 기록에 대해 확인되지 않은 것: 랭킹 API의 `missionCode/missionTitle: null`, 요약 API의 `mission: null`, 공유 HTML에 "미달성"이 없는지, 랭킹 표의 "목표 없음", 엔딩 요약에 목표 줄이 숨겨지는지. 이번 항목 4의 핵심이 "거짓 미달성을 보이지 않는다"인데 화면 쪽 회귀 테스트가 없습니다. 지시서 7("1~6 각각의 회귀 테스트")과 REVIEW_GUIDE P1 "새 분기에 테스트 없음"에 해당합니다. 목(mock)도 null 목표를 만들지 않아서(mock/index.ts:380-382, 474) 목 모드에서도 이 분기를 볼 수 없습니다.
  제안: 백엔드는 `mission_code = NULL` 기록을 넣고 `/api/rankings`, `/api/games/{id}/summary`, `/share/{id}`를 MockMvc로 호출해 null과 "미달성" 부재를 확인합니다. 프론트는 `missionTitle: null` 항목으로 `RankingTable`을 렌더링해 "목표 없음"을 확인하고, `summary.mission = null`일 때 목표 줄이 없는지 확인합니다.

## P2

[P2] backend/src/main/java/com/seah/startupsim/game/EventDefinitionRepository.java:81-98, 210-223 — 새 검증 규칙은 저장뿐 아니라 매 분기 로드에도 적용됨 (확인 필요)
  근거: `turningPoints()/reactions()/moments()`가 `validator::turningPoint` 등으로 매번 검증하고, 실패한 정의는 로그만 남기고 뺍니다. 시드는 테스트로 통과가 확인됐지만, 공개 서버에서 관리자가 고친 정의 중 새 규칙을 어기는 것이 있다면 배포하는 순간 게임에서 빠집니다. 그 경우 진행 중인 게임의 사건 후보가 바뀝니다. 예: 반응·순간 문구의 `{area.*}`, 상권 비교가 없는 DATA, MAJOR+DATA.
  제안: 배포 전에 공개 DB에서 읽기 전용으로 확인하세요. 예: `SELECT code FROM turning_points WHERE source='DATA' AND tier<>'MINOR'`, `SELECT code FROM reaction_templates WHERE body ~ '\{area\.'`, `SELECT code FROM moment_templates WHERE title||success_text||fail_text ~ '\{area\.'`. 걸리는 행이 0건인지 배포 보고에 적습니다.

[P2] backend/src/main/java/com/seah/startupsim/game/EventDefinitionValidator.java:267-276 — `not`·`any` 안에 있는 상권 변수도 "조건에 있는 변수"로 인정함
  근거: `areaComparisons`는 `Negation`과 `any` 그룹도 그대로 따라 내려갑니다. 예를 들어 `{"not":{"var":"area.salesChangePct",...}}`는 데이터가 null이면 참이 됩니다(REVIEW-2A P2 `not`+null). 그러면 `{area.salesChangePct}`가 "자료 없음"으로 그려진 채 "실제 데이터" 태그가 붙습니다. 수정된 테스트 `adminTierAndSourcePersistAndInvalidEnumsAreRejected`는 바로 이 조합을 유효한 경우로 저장합니다(EventFlowIntegrationTest 230-232행). 시드 9개는 모두 최상위나 `all` 안에서 직접 비교하므로 지금은 영향이 없습니다.
  제안: 토큰 허용 집합은 최상위나 `all` 경로의 긍정 비교에서만 모읍니다. 테스트 조건도 `not`이 없는 형태로 바꿉니다.

[P2] backend/src/main/java/com/seah/startupsim/game/TurningPointService.java:87-89 — 선택으로 달성한 목표 알림(`Mission.Event`)이 버려짐
  근거: `evaluate`가 돌려준 "목표 달성! …" 이벤트를 쓰지 않습니다. 화면은 "운영 계획으로"를 누른 뒤 `MissionProgress`에 '달성' 도장만 나오고, 분기 결산과 달리 배너가 없습니다. 계약(API_CONTRACT 434행)은 `game.mission` 반영만 약속하므로 계약 위반은 아닙니다.
  제안: 그대로 둔다면 이유를 기록하세요. 넣으려면 `Chosen`에 선택 필드 `missionEvent`를 추가하고(계약 갱신) 결과 카드에 표시합니다.

[P2] backend/src/main/resources/db/migration/V14_3__review2_fixes.sql:25-30 — 기준 시각이 세션 TimeZone에 의존함
  근거: `flyway_schema_history.installed_on`은 `timestamp`(시간대 없음)이고 V14 적용 때 세션 시간대로 저장됐습니다. `AT TIME ZONE current_setting('TimeZone')`은 V14_3 실행 세션의 시간대로 다시 해석합니다. 두 시점의 JVM·컨테이너 시간대가 다르면 경계가 몇 시간 어긋납니다. 공개 서버 기록이 0건이라 지금은 영향이 없습니다. 테이블 이름 `flyway_schema_history`도 기본값에 기대고 있습니다(현재 설정에서 바꾸지 않았음을 확인함).
  제안: 지금은 기록만 남기면 됩니다. 재사용한다면 고정된 배포 시각 상수를 쓰거나 `settings ? 'event.minor.enabled'`만으로 판정하세요.

[P2] backend/src/main/resources/db/migration/V14_3__review2_fixes.sql:2-21 — 콘텐츠 UPDATE가 `rev`를 올리지 않고, 기존 효과 뒤에 무조건 덧붙임
  근거: `turning_points.rev`가 그대로라서 이후 `game_turning_points.definition_rev`로 수정 전후를 구분할 수 없습니다. `o.on_success || '[...]'`는 관리자가 이미 같은 효과를 넣어 두었다면 중복됩니다. 대기 중인 사건은 스냅샷을 쓰므로 진행 중인 게임 결과는 바뀌지 않습니다.
  제안: 다음 콘텐츠 마이그레이션부터 `rev = rev + 1`을 같이 올리세요. 공개 DB에서 세 사건이 관리자 편집으로 바뀐 적이 없는지(rev가 1인지) 배포 전에 확인합니다.

[P2] backend/src/main/resources/db/migration/V14_3__review2_fixes.sql:23-30 — V14 이전에 만들고 V14 이후에 끝난 게임은 "3년 버티기"로 남음
  근거: 지시서 예시(설정 키 없음만으로 판정)보다 범위를 좁혀, 종료 시각이 V14 전인 기록만 NULL로 바꿨습니다(주석 23행, 테스트 1002 경우). 이런 게임은 V14 배포 뒤 화면에서 목표 진행을 봤고 실제로 판정도 받으므로 근거는 타당합니다. 다만 사용자가 직접 고르지 않은 목표가 "미달성"으로 보일 수 있습니다. 공개 서버 기록이 0건이라 현재 영향은 없습니다.
  제안: 이 선택과 이유를 TASK-011 보고에 한 줄 남기세요.

[P2] docs/api/API_CONTRACT.md:1, 433-434 — 문서 버전 표기가 본문과 맞지 않음
  근거: 머리글을 v1.2에서 v1.3으로 올렸지만, 본문에는 이미 "5. v1.3 추가"(344행)와 "6. 진행 개편 (v1.4)"(376행)가 있습니다. 이번 null 허용 변경은 6.4 아래에 날짜·버전 없이 붙어 있습니다.
  제안: 머리글을 v1.5로 올리고 "6.5 v1.5 (TASK-011)"처럼 날짜와 함께 구분하세요.

[P2] frontend/src/components/Rankings.tsx:54-64 vs GameMilestones.tsx:181, share/game.html:35 — null 목표 표시 방식이 화면마다 다름
  근거: 랭킹은 "목표 없음"을 보여 주고, 엔딩 요약과 공유 페이지는 목표 줄을 숨깁니다. 지시서가 둘 다 허용하므로 틀린 것은 아닙니다.
  제안: 통일할지는 사람이 판단합니다.

[P2] frontend/src/api/mock/index.ts:692-701 — 목 모드에서는 SECOND_SHOP 목표를 달성할 수 없음
  근거: 목의 `current`는 SECOND_SHOP일 때 항상 1이고, 목 선택 처리에도 매장 수 증가와 즉시 판정이 없습니다. 이번 항목 3이 목에는 반영되지 않았습니다. 목 전용이라 실제 서비스 영향은 없습니다.
  제안: 목 전환점에 `SHOP_COUNT` 선택지를 넣고, 선택 시 목표를 판정하도록 맞추거나, 하지 않는 이유를 기록합니다.

## 확인한 것 (문제 없음)
- `Mission.parse(null)`은 `SURVIVE_3Y`를 돌려주지만, 새 null 경로는 모두 `recordedTitle`이나 `ending` 안에서 null을 먼저 거릅니다. `games.mission_code`는 여전히 NOT NULL이라 진행 중 화면(`MissionRepository.state`)에는 영향이 없습니다.
- 순간(moment) 효과에는 `SHOP_COUNT`가 허용되지 않습니다(Validator 161행). 그래서 결산 경로에서 매장 수가 바뀌는 곳은 전환점 선택 하나뿐이고, 판정 지점이 빠진 곳이 없습니다.
- 회식 3번(+20만·체력+1·인맥-1, 100%)과 단골 집중(-12.5만·서비스+1·인맥+1, 100%)은 이제 장단점이 있습니다. 효과 크기도 MINOR 범위 안입니다.
- `EventFlowIntegrationTest`의 DATA 픽스처 조건이 `{}`에서 `area.openings >= 1`로 바뀌었습니다. 새 규칙 때문에 필요한 변경이고, 테스트 의도(DATA 문구 렌더링)는 유지됩니다.
