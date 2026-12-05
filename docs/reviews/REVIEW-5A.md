# REVIEW-5A: TASK-013 1단계 규칙 리뷰 (2026-12-06)

**결론: P0 0건. 병합 전에 P1 4건(데이터 정리 실패 1, 백업 운영 2, CI 확인 1)을 고치거나 확인하면 된다. 재현성·권한·V16은 규칙 위반 없음.**

| 등급 | 개수 |
|---|---|
| P0 | 0 |
| P1 | 4 (그중 "확인 필요" 2) |
| P2 | 12 |

- 리뷰어: Claude Opus (읽기 전용, 테스트 미실행. 메인 실행 결과: 백엔드 266 통과, 프론트 102/104 통과)
- 범위: `git diff ebbf048..HEAD`
  - `task/TASK-013` (sss-013, 4c5c2b9, 1d6f066): L 주간 도전 + D 랭킹 행 링크, V16
  - `task/TASK-013-area` (sss-013b, 495aad8): B 상권 두 곳 비교
  - `task/TASK-013-ops` (sss-013o, bb0c743): 백업 스크립트, restore_check, CI
- 기준: `docs/REVIEW_GUIDE.md`, `docs/tasks/TASK-013.md`, `docs/api/API_CONTRACT.md`, `docs/reviews/REVIEW-4.md`

---

## P1

[P1] TASK-013 `backend/src/main/java/com/seah/startupsim/ingest/DataVersionPurgeService.java:11-16` (V16 연관): 데이터 버전 정리 조건이 `weekly_data_pins`를 보지 않음
  근거: `ELIGIBLE`은 `game_data_pins`, `trade_areas`, `stores` 참조만 확인한다. ACTIVE 버전을 교체하면 예전 버전은 READY가 되는데(테스트 `weeklyReplayKeepsCompetitionAreaSettingsAndPinsAfterUpdates`도 이 흐름을 쓴다), 그 주에 아무도 주간 게임을 시작하지 않았으면 그 버전을 가리키는 것은 `weekly_data_pins`뿐이다. 그러면 `purge()`가 `area_sales_q` 등의 행을 지운 뒤 `DELETE FROM data_versions`에서 `weekly_data_pins.version_id` FK 위반으로 실패하고 트랜잭션 전체가 롤백된다. 데이터는 지워지지 않지만, 주간 고정 행은 계속 남으므로 정리 기능은 그 뒤로 매번 실패한다. 만약 FK가 없었다면 주간 고정 자료가 지워져 그 주 게임이 깨졌을 것이다.
  제안: `ELIGIBLE`에 `AND NOT EXISTS (SELECT 1 FROM weekly_data_pins w WHERE w.version_id=v.id)`를 추가하고, "주간 고정 버전은 정리 대상 아님" 테스트를 추가한다. (V16 이전 파일 수정이 아니라 Java 수정이라 Flyway 규칙과 충돌 없음)

[P1] TASK-013-ops `deploy/pull_backups.ps1:24-28`, `deploy/backup_server.sh:8-11`: 서버 백업이 멈춰도 알 방법이 없음 (실패가 조용히 묻힘)
  근거: 서버 스크립트는 실패를 `backup.log`와 종료 코드로만 남기고, cron에는 MAILTO 같은 알림이 없다. PC의 `pull_backups.ps1`은 서버에 남은 완료본 7개 중 없는 것만 받고 끝나므로, 서버 백업이 며칠 전부터 실패했더라도 예약 작업 결과는 `0x0`(성공)이다. 문서도 "운영자가 로그 최신 시각을 확인"하라고만 한다.
  제안: `pull_backups.ps1`에서 가장 최근 서버 덤프 날짜가 KST 기준 오늘이나 어제가 아니면 0이 아닌 코드로 끝내도록 한다(예약 작업 기록에 실패로 남음). 가능하면 `backup.log` 마지막 `FAILED`/`Completed` 줄도 함께 출력한다.

[P1] TASK-013-ops `deploy/backup_server.sh:24-27`: `pg_dump`가 DB 컨테이너 안에서 실행돼 DB 메모리 한도 300MiB를 같이 씀 (확인 필요)
  근거: `docker exec sss-db-1 ... pg_dump`는 DB 컨테이너의 cgroup(`docker-compose.serve.yml` `mem_limit: 300m`) 안에서 돈다. postgres 서버 + 덤프용 백엔드 + `pg_dump` 클라이언트가 한도를 나눠 쓰게 되어, 상가업소 552,422행을 덤프할 때 한도를 넘으면 OOM으로 postgres 프로세스가 죽고 DB가 복구 재시작하면서 앱 요청이 실패할 수 있다. `nice`/`ionice`는 CPU·IO 우선순위만 낮추고 메모리는 줄이지 않는다. 실제 사용량은 측정하지 않았다.
  제안: 설치 전에 서버에서 한 번 수동 실행하면서 `docker stats sss-db-1`로 최대 메모리를 확인한다. 여유가 적으면 `docker run --rm --network <compose 네트워크> -m 128m postgis/postgis:16-3.5 pg_dump -h db ...`처럼 클라이언트를 별도 컨테이너로 분리한다(이 경우 비밀번호는 `--env-file .env`로 넘기고 명령줄에 넣지 않는다).

[P1] TASK-013-ops `.github/workflows/ci.yml:40` + 프론트 테스트 상태: 병합 뒤 CI가 처음부터 빨간불일 수 있음 (확인 필요)
  근거: 메인 실행 결과가 프론트 "102/104 통과"다. 남은 2개가 실패라면 CI의 `npm test -- --run` 단계가 실패한다. 건너뜀(skip)이라면 문제없다. 어느 브랜치에서 나온 숫자인지도 보고서만으로는 알 수 없다.
  제안: 2개가 실패인지 건너뜀인지 확인한다. 실패면 세 브랜치를 합친 상태에서 고친 뒤 CI를 켠다. 병합 순서는 L·B를 먼저 합치고 ops(CI)를 마지막에 합치는 것을 추천한다(단점: CI 첫 실행이 늦어진다).

---

## P2

[P2] TASK-013 `backend/src/main/java/com/seah/startupsim/game/WeeklyService.java:66-68`: 인증 없는 `GET /api/weekly`가 주간 조건 생성(쓰기)을 일으킴
  근거: 생성은 주 1회라 평소엔 문제없다. 다만 자료가 없어 503(`WEEKLY_UNAVAILABLE`)이 나는 동안에는 홈 화면을 열 때마다 생성 쿼리를 다시 실행한다. 쿼리는 가볍지만(아래 성능 메모 참조) 공개 GET에서 쓰기가 일어나는 구조다.
  제안: 기록만 남기거나, 실패한 뒤 몇 분은 다시 시도하지 않게 막는다(임의 지정).

[P2] TASK-013 `backend/src/main/java/com/seah/startupsim/ranking/RankingRepository.java:49`: `p.status <> 'DELETED' AND p.status = 'ACTIVE'` 조건이 중복
  근거: 동작은 맞다(숨김·삭제 글은 null). `ux_posts_record_game` 유일 인덱스(삭제 제외 게임당 1건) 덕분에 행이 중복되지도 않는다.
  제안: `p.status = 'ACTIVE'`만 남긴다.

[P2] TASK-013 `GameRecordRepository.java:90` ↔ `RankingRepository`: game → ranking → game 패키지 순환 참조
  제안: 주간 순위 계산을 game 쪽 저장소로 옮기거나 인터페이스로 분리한다.

[P2] TASK-013 `ChallengeCopy.java:9-33`: SQL 조각 13개를 담은 enum을 `formatted()`로 끼워 넣음
  근거: 값이 모두 상수라 SQL 주입 위험은 없다. 다만 읽기 어렵고, 예를 들어 `weekly_market_of` 처리가 `create()` 안의 삼항식에 따로 숨어 있다.
  제안: 기록만. 나중에 소스별 SQL 두 벌을 명시적으로 두는 편이 리뷰하기 쉽다.

[P2] TASK-013 `WeeklyConditions.java:118-124`: 주간 마지막 분기가 일반 게임(활성 분기 전체)보다 짧을 수 있음 (확인 필요)
  근거: 연속으로 자료가 있는 분기까지만 운영한다(임의 지정). 고른 상권의 자료가 짧으면 "3년 버티기"(12분기) 목표가 뽑힌 주에는 목표를 달성할 수 없을 수 있다.
  제안: 생성 시 `last_quarter - start + 1 >= 12`가 아니면 SURVIVE_3Y를 빼거나, 후보 상권을 충분한 분기를 가진 곳으로 제한한다(재현성은 유지됨).

[P2] TASK-013 `frontend/src/components/Rankings.tsx:40-42`: 행 클릭이 `window.location.assign`으로 페이지 전체를 다시 불러옴, 키보드로는 행 클릭 불가
  근거: 이름 칸의 `<a>`로 키보드 접근은 된다. `/share`는 서버 렌더 경로라 전체 이동 자체는 맞다.
  제안: 기록만.

[P2] TASK-013 `frontend/src/week.ts:11`: `Math.ceil(day / 7)` 주차 표기
  근거: 11/30(월) 시작 주는 "11월 5주차", 12/7(월)은 "12월 1주차"로 나온다. 지시서 예시의 "12월 2주차"와 감각이 다를 수 있다.
  제안: 표기 규칙(목요일 기준 등)을 정해 문서에 임의 지정으로 남긴다.

[P2] TASK-013-area `frontend/src/pages/AreaComparison.tsx:213-216`: 경쟁 점포가 100곳 이상이면 차이 칸에 "자료 없음" 표시
  근거: 실제로는 자료가 있는데 기존 API가 100건까지만 돌려줘서 차이를 계산할 수 없는 경우다. 아래 안내 문구가 있지만 칸 글자만 보면 사실과 다르다.
  제안: 이 경우에는 "비교 불가(100곳 이상)"처럼 따로 표시한다.

[P2] TASK-013-area `AreaComparison.tsx:41-55` + `CatalogService.java` 리포트 쿼리: 프랜차이즈 수 null이 0으로 바뀜 (확인 필요, 기존 동작)
  근거: 리포트 API가 `coalesce(t.franchise_count,0)`을 쓴다. 점포 행은 있고 프랜차이즈 값만 null이면 비교 화면에 "0곳"이 실측처럼 나온다. 둘 다 0이고 비율도 null인 경우는 프론트가 "자료 없음"으로 바르게 처리한다. 매출 추정치는 "추정치"/"추정치 포함"으로 표시돼 정직성 문제 없음.
  제안: 실제 데이터에 null이 있는지 확인. 있으면 백엔드 API를 바꿔야 하므로 다음 작업으로 미룬다.

[P2] TASK-013-ops `deploy/backup_server.sh:8`: `backup.log`가 계속 커짐, `ionice -c 3`은 IO 스케줄러에 따라 효과 없음
  제안: 기록만. 하루 몇 줄이라 실질 위험은 낮다.

[P2] TASK-013-ops `deploy/restore_check.ps1:44-51`: 행 수를 `trade_areas`, `stores` 두 개만 출력
  제안: `users`, `games`, `game_records`, `posts`, `weekly_challenges`(V16 뒤) 행 수도 출력하면 사용자 데이터 복원을 확인할 수 있다.

[P2] TASK-013-ops `.github/workflows/ci.yml:3-6,36`: `task/**` push와 PR이 같은 커밋을 두 번 돌림, Node 24는 저장소에 근거 없음(engines/.nvmrc 없음, 임의 지정)
  제안: 기록만. 필요하면 `.nvmrc` 추가.

---

## 확인 결과 (문제 없음)

### L 재현성
- 결정론: `weekStart:라벨` SHA-256으로 시드·배경·후보·목표·업종·상권 인덱스를 고른다. 후보 목록은 `COLLATE "C"`로 정렬하고, 사장님 능력치는 기존 `OwnerCandidates`(기존 시드 기반 생성기)를 그대로 쓴다. 새 `EventRandom` 스트림은 없다. 테스트에서 지우고 다시 만들어도 지문이 같고, 다음 주는 다르다.
- 동시 생성: `week_start` PK + `ON CONFLICT DO NOTHING` + REPEATABLE READ. 진 쪽은 직렬화 실패(40001) 뒤 `exists`를 확인한다. 부모 행과 pins·rivals·자치구 평균이 한 트랜잭션에서 커밋되므로 반쯤 만들어진 주는 보이지 않는다. 스케줄러와 즉석 생성이 겹쳐도 같은 경로다.
- 엔진 입력 고정: settings, seed, 시작·끝 분기, pins(`weekly_data_pins`), 경쟁 점포(`weekly_rivals`, 일반 창업과 같은 매핑·300m 규칙), 사건용 상권 유형(`event_area_type`), 자치구 평균(`weekly_district_averages`, `MarketDataRepository.java:55-58`)을 모두 생성 시점에 복사한다. 테스트는 주 중간에 stores 삭제, trade_areas 이름·구·유형 변경, ACTIVE 교체, 초기 자본 변경 뒤에도 다른 사용자의 결과가 같음을 확인한다.
- 기존 결과 불변: 일반 게임은 `weekly_market_of IS NULL`이라 기존 평균 쿼리를 그대로 쓴다. `ChallengeService` 리팩터링은 기존 SQL과 같다(capital·opened_turn·`opened_turn = 0 ORDER BY id`). 골든 리소스 변경 없음.
- 주간 게임을 일반 도전으로 다시 하면 `weekly_of`는 NULL, `weekly_market_of`는 이어받는다(주간 랭킹 미포함, 결과는 재현).

### L 랭킹
- 사용자당 최고 1개: `DISTINCT ON (user_id)` + 같은 점수 순서 + `game_id`.
- 정렬: `SCORE_ORDER`를 일반 배치와 공유(생존 → 누적 → 최고 분기 → 매장 수), `RANK()` 공동 순위, `ORDER BY rank, game_id`가 일반 랭킹과 같다.
- 진행 중 게임 제외: `game_records`만 읽는다. 4주 범위·월요일·미래 400, limit 1~100.
- 일반 랭킹 집계 불변: 배치 SQL은 순서 문자열만 상수로 바꿨고 내용은 같다.

### 보안·권한·멱등
- `POST /api/weekly`: `GuestAuth.resolve`, 키 1~100자, (사용자, 주, 키) 단위 캐시 + 사용자 행 잠금. 남의 게임을 읽거나 바꾸는 경로는 없다. 주간 조건·랭킹 공개 정보에는 사장님 능력치와 공개 닉네임만 나온다.
- D: `recordPostId`는 `category='RECORD' AND status='ACTIVE'`인 글만 돌려준다(숨김·삭제는 null, 테스트 있음).

### V16
- 새 테이블 추가와 nullable 컬럼 추가뿐이라 기존 행을 다시 쓰지 않는다. 부분 인덱스(`weekly_of IS NOT NULL`)는 기존 DB에서 비어 있어 빠르다. 랭킹 스냅샷 CHECK는 건드리지 않는다(주간 랭킹은 직접 조회). 새 DB와 기존 공개 DB 모두 안전하다고 판단한다.
- 성능: 생성은 주 1회이고, 상가업소 조회는 `small_code`/공간 조건으로 일반 창업과 같은 형태(300m)다. 후보 쿼리는 시작 분기 하나에 대한 `area_sales_q` 조회다. 1GB 서버에서 무겁다고 보지 않는다. 주간 랭킹은 `game_records_weekly_scores` 인덱스를 쓴다.

### B
- 숫자가 없을 때는 "자료 없음", 불러오는 중에는 "불러오는 중…"으로 나뉜다. 매출 추정치에는 "추정치"를 붙이고, 유동인구는 절대값이 아니라 순위만 보여 준다. 더 나은 쪽을 강조하지 않는다.
- 기존 창업 흐름: `choose()`가 위치·경쟁점을 초기화하므로, 비교 화면에서 고르면 위치 선택으로 바로 이어진다. 리포트 오류는 `setError` 대신 카드 안 경고로 바뀌었다(동작 회귀는 아님). 백엔드 변경 없음, 390px에서는 700px 이하 1열 배치.

### 운영
- 백업 스크립트는 오래된 날짜 이름 덤프 파일만 지운다(`sss-YYYYMMDD.dump`, 심볼릭 링크 제외, 7개 초과분). DB 행이나 볼륨 삭제는 없다. 덤프가 성공하기 전에는 최종 이름으로 바꾸지 않는다. 비밀번호는 컨테이너 안 환경 변수로만 쓰여 호스트 명령줄이나 로그에 나오지 않는다.
- `restore_check`는 로컬 Docker 엔드포인트만 허용하고 `--network none`, 포트·마운트 없이 새 컨테이너를 만든 뒤 `rm -f -v`로 지운다. 공개 서버·메인 DB(5433)에는 접근하지 않는다.
- CI: `permissions: contents: read`, 비밀값 없음, E2E 없음. `check`는 `simulation`/`benchmark` 태그(5433 사용)를 제외한다.

### 세 브랜치 병합
- 겹치는 파일 없음(L: 백엔드·`frontend/src/{App,api,components,pages/Weekly,Home,GamePage}`·`style.css`·API 계약, B: `ShopSetup.tsx`와 새 파일, ops: `.github`·`deploy`·`README`·`DEPLOY.md`). 텍스트 충돌 가능성은 낮다.
- API 계약 v1.5는 L만 올린다. B는 API 변경 없음.
- 주의: `RankingEntry.recordPostId`가 필수 필드로 추가됐으므로, B 테스트나 목에서 랭킹 행을 직접 만들면 tsc가 실패할 수 있다(현재 B diff에는 없음). 각 worktree의 미커밋 `docs/tasks/TASK-013.md`는 한 번만 커밋한다. 합친 뒤 `clean check`와 프론트 test/lint/build를 한 번 더 돌린다.
