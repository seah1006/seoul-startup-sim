# REVIEW-4A: TASK-012 (A 같은 조건 도전 + C 사건 목표 알림) / TASK-012-e2e 1단계 규칙 리뷰

**결론: P0 없음. 합쳐도 되지만 P1 4건(테스트 빈 곳 2, E2E·V15 연결 1, 반영 전 확인 1)은 이번에 고치거나 이유를 남길 것.**
**개수: P0 0 · P1 4 · P2 11**

- 대상 1(주): `sss-012` `task/TASK-012`, `git diff ce28d47..HEAD` (b2d44b7, 4c49aef, d797e2a)
- 대상 2(부): `sss-012e` `task/TASK-012-e2e`, `git diff ce28d47..HEAD` (334e17d)
- 기준: docs/REVIEW_GUIDE.md, docs/tasks/TASK-012.md(미커밋), docs/api/API_CONTRACT.md v1.4, docs/DESIGN.md
- 읽기 전용 리뷰. 테스트는 돌리지 않았다(메인 담당). 아래 "통과 확인"은 코드 읽기로 확인한 것이다.

---

## 통과 확인 (문제 없음)

### (1) 재현성: 엔진 입력 복사
엔진이 읽는 값을 코드에서 추적해 복사 여부를 대조했다.

| 엔진 입력 | 출처 | 도전 게임 복사 |
|---|---|---|
| 난수 | `games.seed`만 사용(`EventRandom.stream(seed, turn, purpose, code)`, `QuarterCalculator` seed^turn). gameId·userId를 난수에 쓰는 곳 없음 | O (`seed`) |
| 기간 | `start_quarter`, `last_quarter` | O |
| 밸런스 | `games.settings` 스냅샷. 진행 중 `game_settings` 직접 읽는 곳 없음(생성 시에만) | O |
| 목표 | `mission_code` | O, `mission_achieved_turn`은 NULL로 시작 |
| 시작 현금 | `cash = initial_capital` (창업 시 현금 변화 없음) | O (`initial_capital`로 둘 다) |
| 분기 자료 | `game_data_pins` | O 전부 |
| 사장님 | background, 능력치 6종, focus_stat_1/2 | O, 단 진행 중 바뀐 `owners`가 아니라 생성 시 스냅샷 `challenge_owner_stats`에서 복원 |
| 가게 | area_code, area_name, district_code(임대료 키), service_code/name, geom, capital, area_m2, opened_turn | O, `closed_turn`은 의도적으로 제외 |
| 사건 조건용 상권 유형·업종 분류 | 기존: 라이브 `trade_areas.area_type_name`, `service_industries.category` | 새 `shops.event_area_type` 스냅샷으로 고정 후 복사, 업종은 'FOOD' 고정(P2-1 참고) |
| 초기 경쟁점 | `rivals` 중 `opened_turn = 0` | O. 사건·이웃 이벤트로 생기는 가상 경쟁점은 `opened_turn = turn + 1 ≥ 1`이라 섞이지 않음. `closed_turn` 제외로 원본 진행 중 닫힌 것도 열린 상태로 시작. `ORDER BY id`로 폐점 선택 순서(`ORDER BY opened_turn, id`) 유지 |
| version | 1 (원본 창업 직후와 같음) | O |
| shop_count, negative_quarters, current_turn | 기본값 1, 0, 0 | O |

- `game_modifiers`, `game_flags`, `game_turning_points`, `idempotency_keys`는 시작 시점에 비어 있어 복사 대상 아님.
- 사건 정의(`turning_points`, 소사건·순간 정의)는 원본·도전 모두 라이브 정의를 읽는다. 계약 7절에 "관리자에서 정의를 고치면 재현 보장 밖"이라고 적혀 있어 기존 엔진과 같은 범위다.
- `DataVersionPurgeService`는 pin이 하나라도 있으면 지우지 않고, 원본의 pin은 종료 뒤에도 남으므로 도전 시점에 pin이 가리키는 자료가 사라질 일은 없다.
- 기존 게임·골든 불변: `backend/src/test/resources` 변경 없음. 새 난수 스트림 없음. `GameService.create`에 추가된 UPDATE는 난수를 쓰지 않는다. `EventContextFactory`의 업종 'FOOD'는 창업 검사(`category = 'FOOD' AND has_sales`)와 같아 새 게임 값이 바뀌지 않고, 이전 게임(`event_area_type` SQL NULL)은 기존 라이브 조회 그대로다.

### (2) 보안·권한
- `GET /api/challenges/{id}`: `g.status = 'ENDED'`이고 `game_records`가 있을 때만 응답. 진행 중·없는 게임 모두 같은 404·같은 문구라 존재 여부도 드러나지 않는다. 노출 항목은 공개 공유 페이지(`/share/{id}`)와 같은 수준이고, 닉네임은 `DISPLAY_NICKNAME`(탈퇴 표기) 정책을 따른다.
- `POST`: `GuestAuth.resolve`로 인증(무인증 401 테스트 있음). 원본은 읽기만 하고, 새 게임 `user_id`는 요청자. 남의 게임을 조작할 경로 없음.
- 멱등: `(user_id, source_game_id, key)` PK + users 행 `FOR NO KEY UPDATE`로 같은 사용자 요청 직렬화, 응답은 같은 트랜잭션에 저장. 실패(400/409)는 롤백되어 캐시되지 않음.
- 409 `CHALLENGE_UNAVAILABLE` 근거: `challenge_owner_stats IS NULL`. V15에서 첫 정산 전 게임만 채우고, 능력치를 바꾸는 경로(`GameRepository` 분기 성장, `EventEffectService` Stat 효과)는 모두 첫 정산 이후라 근거가 맞다. 이미 정산한 이전 게임은 추측 복원하지 않는다.

### (3) Flyway V15
- 컬럼 추가는 모두 NULL 허용, 기존 행 값 변경은 새 컬럼(`challenge_owner_stats`, `event_area_type`)뿐. `game_records`의 기존 값·랭킹 인덱스 변경 없음. V1~V14_3 수정 없음.
- 새 DB(빈 테이블)에서도 UPDATE 두 개는 0행으로 안전.
- `trade_areas.area_code`는 PK라 `UPDATE shops ... FROM trade_areas` 다중 매칭 없음.

### (4) 엔딩 비교
- `ChallengeRecord.compare`: 생존 분기 → 누적 순이익 → 최고 분기 순이익 → 매장 수, 모두 큰 쪽이 이김. `RankingBatch`의 `ORDER BY survived_quarters DESC, total_profit DESC, best_quarter_profit DESC, shop_count DESC`와 같다. 네 값이 모두 같으면 TIE(랭킹의 공동 순위와 같은 의미).
- 비교 값은 양쪽 모두 `game_records`(엔딩 스냅샷)에서 읽는다. 화면 표의 원본 값(`summary.challenge`)과 내 값(`challengeComparison`)이 같은 출처라 숫자가 사실과 맞다. 단 P2-3 참고.

### (5) C: 사건 선택 목표 달성 이벤트
- `MissionRepository.evaluate`는 `UPDATE ... WHERE mission_achieved_turn IS NULL`의 변경 행 수로 이벤트를 만든다. 이미 달성했으면 null이므로 중복 없음. 결산 판정(`AdvanceService:52`)과 같은 함수라 같은 형식.
- 응답은 `turns.cache(... "turning-point-choice" ...)`로 캐시되어 같은 키 재전송은 최초 응답(이벤트 포함)을 그대로 돌려준다. 계약 7절에 명시됨.
- 백엔드 테스트 `alreadyAchievedBranchDoesNotNotifyAgain`, 프론트 테스트(배너 표시, 다음 2호점 사건에서 null) 있음.

### (6) 재현 테스트
- `EventFlowIntegrationTest.challengeReplaysOriginal`: 원본 8분기(분기 결정 + 사건 선택 포함, 사건이 실제로 한 번 이상 나왔는지 단언) → 매각 → `stores` 전부 삭제, `game_settings.initialCapital` 변경, 원본 초기 경쟁점 `closed_turn = 7` 설정 → 도전 생성 → 시작 상태(owner/shop/cash/version/mission/분기)·seed·settings·초기 rivals·pins 비교 → 같은 선택으로 8분기 → 분기별 결과 목록, `turn_results` 전체 행, `game_turning_points` 전체 행, `game_records` 결과 비교 → `TIE` 확인. 요구한 핵심은 검증한다. 원본 진행 중 능력치가 바뀌는 활동(STUDY 등)을 쓰므로 `challenge_owner_stats` 스냅샷도 함께 검증된다.

---

## P1

[P1] backend/src/test/java/com/seah/startupsim/game/EventFlowIntegrationTest.java:142 — 이번에 새로 고정한 엔진 입력(`shops.event_area_type`)과 다른 사용자의 도전이 재현 테스트에 없다
  근거: 재현 테스트는 원본 이후 `stores`와 `game_settings`만 바꾼다. 이번 diff가 라이브 조회에서 스냅샷으로 바꾼 `trade_areas.area_type_name`(사건 조건 `area.areaType`)을 원본 이후에 바꾸지 않으므로, 스냅샷을 안 쓰고 라이브를 읽어도 테스트가 통과한다. 또 도전자가 원본과 같은 `user`(자기 게임 재도전)여서, 다른 사용자가 도전할 때(실제 주 사용처) 재현되는지는 증명되지 않는다(코드상 엔진이 userId를 쓰지 않아 통과할 것으로 보이지만 테스트가 지켜 주지 않음).
  제안: 원본 종료 뒤 `UPDATE trade_areas SET area_type_name = '다른유형'`(가능하면 `service_industries.category`도)을 추가하고, `auth.create().userId()`로 만든 두 번째 사용자로 `challenges.create`와 `play`를 돌린다. 이름을 바꾼 도전은 사건 문구(`EventText.render`의 가게 이름)가 달라질 수 있으니 숫자 컬럼만 비교하는 별도 단언으로 둔다.

[P1] backend/src/main/resources/db/migration/V15__challenge.sql:7 — V15 백필(기존 DB 경로)을 검증하는 테스트가 없다
  근거: 409 테스트(`EndingIntegrationTest.java:416`)는 `challenge_owner_stats`를 직접 NULL로 만들어 흉내 낸다. 실제 판정 근거인 "V15 시점에 turn_results가 있는 게임은 NULL, 없는 게임은 능력치와 `event_area_type`을 채움"은 어디에서도 실행되지 않는다. 기존 DB에서만 타는 경로라 깨져도 CI가 모른다.
  제안: 마이그레이션 SQL의 두 UPDATE를 테스트에서 그대로 실행(또는 Flyway `target=14_3`로 띄운 뒤 행을 넣고 V15 적용)해서, 정산한 게임 → `replayable=false`·409, 미정산 게임 → `replayable=true`·`event_area_type`이 당시 `area_type_name`과 같음을 확인한다. 최소한 SQL을 상수로 공유해 한 번 실행해 보는 수준이라도.

[P1] (확인 필요) sss-012e docs/E2E.md:5,17 — A가 합쳐진 뒤 E2E 로컬 실행이 V15 없는 DB에서 깨진다
  근거: E2E.md는 `SPRING_FLYWAY_ENABLED=false`로 로컬 DB 스키마를 건드리지 않는다. A가 main에 합쳐지면 `GameService.create`가 `games.challenge_owner_stats`를, 창업이 `shops.event_area_type`을, `GameRepository.game`이 `challenge_of`를 읽고 쓰므로, V15가 적용되지 않은 로컬 DB(5433)에서는 시나리오 1의 첫 단계(게임 생성)부터 SQL 오류가 난다. TASK-012는 E2E에 "스키마 변경 금지"를 걸어 두어 둘이 충돌한다. 로컬 DB가 이미 V15인지는 확인하지 않았다.
  제안: A 머지 후 도전 흐름 E2E를 지시할 때 "로컬 DB에 V15 적용(사용자 승인)"을 단계로 넣고, E2E.md에 "백엔드 스키마 버전과 DB가 맞아야 함, 다르면 `flyway info`로 확인"을 한 줄 추가한다.

[P1] (확인 필요) frontend/src/components/Rankings.tsx:67, backend/src/main/resources/templates/share/game.html:54 — 배포 직후 랭킹·공유의 "같은 조건으로 도전"이 기존 기록 전부에서 막힌다
  근거: V15 이전에 정산한 게임은 모두 `replayable=false`다. 배포 시점에 존재하는 종료 기록은 전부 정산을 했으므로(첫 정산 전에는 매각 불가) 랭킹·공유 페이지의 버튼을 누르면 모두 "도전할 수 없어요"가 된다. 기능 자체는 지시서대로지만 12/14 시연 때 랭킹 상위 기록으로 도전을 보여 주려면 새 기록이 랭킹에 있어야 한다. 랭킹 응답에는 `replayable`이 없어 버튼을 숨길 방법도 없다.
  제안: (a) 시연 전에 새 게임 기록을 미리 만들어 두는 운영 메모를 남기거나, (b) 랭킹 응답·공유 페이지에 `replayable`(=`games.challenge_owner_stats IS NOT NULL`)을 추가해 불가 기록은 버튼을 감춘다. (b)는 계약 변경이므로 v1.4 문서부터 고친다. 사람이 판단.

---

## P2

[P2-1] backend/src/main/java/com/seah/startupsim/game/EventContextFactory.java:47 — 업종 분류를 스냅샷하지 않고 `'FOOD'` 문자열로 고정
  근거: 지금은 창업이 FOOD만 허용해 결과가 같지만, 업종 정책이 넓어지면 조용히 틀린 값이 된다. `event_area_type IS NOT NULL`을 "스냅샷 있음" 플래그로 겸용해 의미가 숨어 있다.
  제안: `shops.event_industry_category`를 같이 저장하거나, 최소한 "창업은 FOOD만 허용하므로" 주석을 단다.

[P2-2] backend/src/main/resources/db/migration/V15__challenge.sql:4 — `event_area_type`이 jsonb 3상태(SQL NULL=스냅샷 없음, JSON null=유형 없음, 문자열)라 읽기 어렵다
  제안: 컬럼 COMMENT 또는 마이그레이션 주석으로 세 상태의 뜻을 적는다. 또는 `text` + `has_event_snapshot boolean`.

[P2-3] frontend/src/components/GameMilestones.tsx:213-221 — 비교표는 생존·누적 순이익만 보여 주는데, 결과는 최고 분기 순이익·매장 수로 갈릴 수 있다
  근거: 두 값이 같고 뒤 기준으로 갈리면 표의 숫자는 같은데 "이겼어요/졌어요"가 나온다. 숫자 자체는 사실이지만 사용자가 이유를 알 수 없다.
  제안: 앞 두 값이 같을 때만 "최고 분기 순이익·매장 수로 판정" 한 줄 또는 해당 행을 덧붙인다(계약 `challengeComparison`에 두 값 추가 필요 시 문서 먼저).

[P2-4] frontend/src/pages/Challenge.tsx:35 — 멱등 키를 이름 수정 후에도 재사용
  근거: 서버는 성공했지만 응답이 네트워크에서 유실된 뒤 사용자가 이름을 고쳐 다시 누르면 처음 이름의 게임이 돌아온다. 실패(400/409)는 캐시되지 않아 문제없다.
  제안: 이름 입력이 바뀌면 `key.current = null`. 사소함.

[P2-5] backend/src/main/java/com/seah/startupsim/web/ShareRepository.java:25 — `'탈퇴한 사장님'` 문자열 중복
  제안: `GameRecordRepository.DELETED_NICKNAME` 재사용.

[P2-6] backend/src/main/resources/db/migration/V15__challenge.sql:1,16 — `games.challenge_of` 인덱스 없음, `challenge_requests` 정리 정책 없음
  근거: 지금은 challenge_of로 조회하는 곳이 없고 행 수도 적어 문제 아님. `challenge_requests`는 응답 JSON 전체를 영구 보관한다(기존 `idempotency_keys`와 같은 방식).
  제안: 기록만. 나중에 "이 기록에 도전한 사람" 기능을 만들면 인덱스 추가.

[P2-7] backend/src/test/java/com/seah/startupsim/game/EndingIntegrationTest.java — `Idempotency-Key` 없음/101자 400 경로 테스트 없음
  제안: `challengeHttpContract`에 한 줄씩 추가.

[P2-8] frontend/src/test/challenge.test.tsx — 프론트 비교표는 비김만 검사
  근거: 이김/짐 판정은 백엔드 단위 테스트로 검증되지만 문구 매핑(`WIN→이겼어요` 등)은 TIE만 렌더링 확인.
  제안: 목 요약을 직접 넣어 WIN/LOSS 문구를 한 번씩 확인.

[P2-9] (확인 필요) 이름을 바꾼 도전은 사건·반응 문구가 원본과 다를 수 있다
  근거: `NeighborhoodEventService.render → EventText.render(text, shop)`가 가게 이름을 넣는다. 숫자·판정은 같고 문구만 다르며, 이는 의도된 동작으로 보인다. 계약 7절의 "재현" 범위에 "가게 이름이 들어간 문구는 제외"를 한 줄 적으면 오해가 없다.

### E2E (sss-012e)

비밀값: `.env`는 경로만 적고 내용을 출력하지 않는다(값을 프로세스 환경 변수로만 읽음). 코드·문서·lock 파일에 키·토큰 없음. 공개 서버 쓰기: 시연은 `isLoopback(BASE_URL)`이 아니면 첫 줄에서 skip되고, 두 시나리오 모두 `context.route`로 GET/HEAD/OPTIONS 외 요청을 막고 막힌 목록이 비어 있어야 통과한다. 스모크의 `request.get`도 GET뿐이다. vitest: `vite.config.ts`의 `test.exclude`에 `e2e/**`를 추가해 `*.spec.ts`를 집지 않는다. 기본 include(`**/*.{test,spec}.?(c|m)[jt]s?(x)`)라면 제외가 꼭 필요했던 설정이다.

[P2-10] sss-012e frontend/e2e/demo.spec.ts:12 — 루프백 판정이 BASE_URL만 본다
  근거: Vite 프록시 대상은 `VITE_API_TARGET`(기본 `http://localhost:8081`)에서 온다. 누군가 `.env.local`에 공개 서버를 `VITE_API_TARGET`으로 넣고 `npm run e2e`를 돌리면, BASE_URL은 localhost라 쓰기 시연이 그대로 공개 서버 DB에 기록을 만든다(`guardWrites`도 origin이 localhost:5173이라 통과). 지금 `.env.local`들에는 이 값이 없어 실제 위험은 낮다.
  제안: `playwright.config.ts`나 demo 시작부에서 `process.env.VITE_API_TARGET`이 있으면 루프백인지 함께 확인하고, 아니면 skip.

[P2-11] sss-012e docs/E2E.md:46, frontend/tsconfig.json — 공개 서버 주소(IP 포함 sslip 호스트)가 문서에 있고, `e2e/*.ts`는 tsconfig `include`(src, vite.config.ts) 밖이라 타입 검사를 받지 않는다
  근거: 주소는 비밀값이 아니고 저장소 다른 곳에도 있을 수 있어 규칙 위반은 아님. 타입 오류는 Playwright가 실행할 때만 드러난다(eslint는 검사함).
  제안: 문서는 `$env:BASE_URL = '<공개 서버 주소>'`로 바꿀지 사람이 판단. tsconfig include에 `e2e`, `playwright.config.ts` 추가(필요하면 `@playwright/test` 타입).
