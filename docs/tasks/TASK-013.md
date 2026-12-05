# TASK-013: 게임성 + 운영 개편 (주간 도전, 랭킹 링크, 상권 비교, DB 백업, CI)

- 사용자 요청(2026-12-06): 발표(2026-12-14 월) 전에 게임성과 운영 개편을 바로 진행. 끝나면 main 병합·배포.
- 이 문서의 규칙·숫자 중 사용자가 정하지 않은 것은 **임의 지정**이다(문서·보고에 그렇게 표시).
- 작업 분할(worktree는 서로 다른 폴더, 파일 겹침 최소화)
  - **TASK-013 (L + D)**: `task/TASK-013`, `C:\Users\my\dev\sss-013` — 주간 도전, 랭킹 행 링크. 백엔드 + 프론트.
  - **TASK-013-area (B)**: `task/TASK-013-area`, `C:\Users\my\dev\sss-013b` — 상권 두 곳 비교. 프론트 중심(`ShopSetup.tsx` 주변).
  - **TASK-013-ops (M + CI)**: `task/TASK-013-ops`, `C:\Users\my\dev\sss-013o` — DB 백업 스크립트, GitHub Actions. 앱 코드 변경 없음.
- 공통 규칙
  - 배포된 Flyway V1~V15 수정 금지. 새 마이그레이션은 TASK-013만 `V16__weekly_challenge.sql`(필요하면 V16_1). 다른 두 작업은 마이그레이션 금지.
  - 골든 테스트 리소스(`backend/src/test/resources`) 변경 금지. 기존 게임·도전 결과가 바뀌면 안 된다. 새 난수 스트림 금지(시드 생성용 해시는 난수 스트림이 아니므로 허용, 아래 L 참조).
  - push·배포·공개 서버 접속 금지. 메인 저장소 폴더 수정 금지. 메인 DB(localhost:5433) 쓰기 금지(테스트는 Testcontainers).
  - 실제 상호·브랜드를 가상 이벤트·반응에 쓰지 않는다. 화면 문구는 존댓말·짧게. 기존 "장부" 디자인을 따른다.
  - API가 바뀌면 `docs/api/API_CONTRACT.md`를 먼저 고치고 v1.5로 올린다(머리말과 절 제목 일치). B는 API를 바꾸지 않는 것을 원칙으로 한다.
  - 리뷰 기준 `docs/REVIEW_GUIDE.md`를 미리 지킨다.

## L. 주간 도전 (TASK-013)

### 목적
매주 모든 플레이어가 **같은 출발 조건**(시드·상권·업종·위치·사장님·목표·데이터 버전)으로 겨루는 주간 랭킹. TASK-012의 "같은 조건으로 도전" 복사 구조를 재사용한다.

### 규칙 (임의 지정)
- 주 단위: 월요일 00:00 ~ 일요일 23:59:59 KST. 주 식별자 `week_start`(그 주 월요일 날짜).
- 주간 조건은 서버가 만든다. 생성 시점: 월요일 00:05 KST 스케줄러 + 요청 시 없으면 즉석 생성(서버가 그 시각에 꺼져 있었어도 동작). 동시 요청에도 주당 1개만(PK/유니크로 보장).
- 조건 결정은 **결정론적**: `week_start`로부터 해시한 값으로 시드·후보를 고른다. 같은 DB 상태면 같은 주에 같은 조건이 나온다.
  - 업종: 외식·커피 등 창업 가능한 업종 중 하나. 상권: 그 업종 매출이 있는 상권 중 하나(매출 없는 상권 84곳 제외 규칙 유지). 위치: 상권 중심점(centroid)이 폴리곤 밖이면 폴리곤 안의 점(ST_PointOnSurface).
  - 사장님: 배경 1종 + 그 배경의 기존 후보 생성 규칙으로 만든 능력치 6종, 집중 능력치. 목표: 5종 중 하나(동네 5위·2호점처럼 어려운 것도 포함).
  - 시작 분기·마지막 분기·밸런스 설정 스냅샷·데이터 버전(pins)은 생성 시점의 ACTIVE 버전으로 고정해 주간 조건 행에 저장. 경쟁 점포도 생성 시점에 복사해 둔다(주 중간에 stores가 바뀌어도 같은 경쟁 상황).
- 플레이: 사장님 이름·가게 이름만 플레이어가 정한다. 창업 완료 상태(첫 분기 운영 결정 대기)로 시작. 횟수 제한 없음.
- 주간 랭킹: 그 주 조건으로 만든 게임 중 **끝난 기록**만. 사용자당 **최고 기록 1개**만 표시. 정렬은 기존 랭킹과 같은 순서(생존 분기 → 누적 순이익 → 최고 분기 순이익 → 매장 수). 주가 지나도 지난 주 기록은 그대로 조회 가능(최근 4주).
- 주간 게임도 일반 랭킹·공유·인증글에 그대로 오른다(기존 집계 변경 없음).

### 데이터·API (계약 v1.5)
- DB(V16): 주간 조건 테이블(예: `weekly_challenges(week_start date PK, seed, start_quarter, last_quarter, settings jsonb, area_code, service_code, geom, background, stats jsonb, focus_stats, mission_code, created_at …)` + 고정 pins·경쟁 점포 보관 방식은 구현자가 정하되 근거 보고). `games.weekly_of date NULL`, `game_records.weekly_of date NULL`(엔딩 시 복사). 랭킹 스냅샷에 주간 종류를 넣는다면 CHECK 제약을 새 마이그레이션으로 확장.
- `GET /api/weekly` (인증 불필요): 이번 주 조건 요약(상권·업종·시작 분기·목표·사장님 배경·능력치, 주 시작·끝, 참가 기록 수, 1위 요약).
- `POST /api/weekly` (게스트·회원 토큰, `Idempotency-Key`): `{ ownerName?, shopName? }` → `201 GameState`. 이름 검증은 기존과 같게.
- `GET /api/weekly/rankings?week=YYYY-MM-DD&limit=` (인증 불필요): 사용자당 최고 기록 순위. week 생략 시 이번 주. 최근 4주 밖은 400.
- `GameState`·엔딩 요약에 `weekly: { weekStart } | null`.

### 화면
- 홈에 "이번 주 도전" 카드(조건 요약 + 1위 기록 + "도전하기").
- `/weekly`: 조건 영수증 카드, 이름 입력, 도전 시작, 주간 순위 표(이번 주/지난 주 전환).
- 게임 상단 띠: "이번 주 도전 중 · 12월 2주차"처럼. 엔딩에 "주간 순위 N위" 표시(기록 확정 직후 계산 가능하면 즉시, 아니면 "랭킹 반영까지 잠시" 안내).

### 테스트 (필수)
- 같은 주는 같은 조건(결정론), 주마다 조건이 바뀜, 동시 생성 요청에도 1개.
- 주간 게임 두 개(다른 사용자)에 같은 선택 → 같은 결과(재현). 주 중간에 stores·trade_areas·ACTIVE 버전이 바뀌어도 그 주 게임은 고정값 사용.
- 주간 랭킹: 사용자당 최고 1개, 정렬 순서, 진행 중 게임 제외, 4주 범위 400.
- 인증 401, 멱등 키 재요청 같은 게임, 이름 검증 400.
- 프론트: 홈 카드, `/weekly` 화면, 순위 표, 목(mock) API.

## D. 랭킹 행 링크 (TASK-013)
- 전체·업종·상권·주간 랭킹의 각 행을 누르면 그 기록의 공유 페이지(`/share/{gameId}`)로 이동. 그 게임의 엔딩 인증글이 있으면 "인증글" 링크도 함께 표시(응답에 `recordPostId: number | null` 추가, 삭제·숨김 글은 null).
- 테스트: 인증글 있음/없음/숨김 각각.

## B. 상권 두 곳 비교 (TASK-013-area)
- 동네 찾기(창업 전) 화면에서 상권을 하나 고른 상태로 "비교에 추가" → 두 번째 상권을 검색해 고르면 두 상권을 나란히 비교.
- 비교 항목(선택한 업종 기준, 기존 상권 리포트 API를 두 번 호출해 만든다): 분기 매출, 점포 수·프랜차이즈 수, 개업률·폐업률, 유동인구 순위(서울 상위 N%), 반경 경쟁 점포 수(기존 API가 있으면). 값이 없으면 "자료 없음"(추정치를 실측처럼 보이지 않게). 더 나은 쪽 강조는 하지 않는다(좋고 나쁨이 항목마다 다름) — 숫자와 차이만.
- 비교 중 한쪽을 골라 바로 창업 위치 선택으로 이어지게.
- 모바일 폭(390px)에서도 깨지지 않게 세로 배치.
- 테스트: 비교 추가·교체·해제, 자료 없음 표시, 목 모드 동작.
- 백엔드 변경이 꼭 필요하면 먼저 메인에게 알리고 기다리지 말고 보고서에 이유를 적은 뒤 프론트만으로 가능한 범위로 구현.

## M. DB 백업 + CI (TASK-013-ops)

### DB 백업 (비용 0원 방식, 임의 지정)
- 서버(Oracle VM, 디스크 여유 약 36GB, 메모리 1GB)에서 매일 04:30 KST `pg_dump -Fc`를 DB 컨테이너 안에서 실행 → 서버 `~/sss/backups/sss-YYYYMMDD.dump`. **7일분만 보관**(오래된 백업 파일만 삭제, DB 데이터는 건드리지 않음).
  - 산출물: `deploy/backup_server.sh`(서버에서 실행, 실패 시 0 아닌 종료 코드와 로그 `~/sss/backups/backup.log`), cron 등록 방법은 `deploy/server_setup.sh`에 추가하거나 별도 `deploy/install_backup_cron.sh`.
  - 메모리 1GB 고려: 덤프는 압축 포맷 1개 프로세스, `nice`/`ionice`로 낮은 우선순위.
- 집 PC로 사본 가져오기: `deploy/pull_backups.ps1`(scp로 최근 백업을 `%USERPROFILE%\.sss-deploy\backups\`에 받고 14일분 보관). Windows 예약 작업 등록 방법을 문서에.
- 복원 리허설 스크립트: `deploy/restore_check.ps1` — 받은 덤프를 **로컬의 새 임시 Docker 컨테이너**(postgis/postgis:16-3.5, 공개 서버·메인 DB 아님)에 복원하고 주요 테이블 행 수(상권 1,650, 상가업소 552,422 등)와 flyway 최신 버전을 출력한 뒤 컨테이너를 지운다.
- `docs/DEPLOY.md`에 백업·복원 절차 절 추가.
- 이 작업에서는 서버에 접속하지 않는다. 설치·실행은 메인이 리뷰 후 직접 한다. 로컬에서는 `bash -n`, PowerShell 구문 검사, 그리고 restore_check는 **메인 DB에서 새로 뜬 덤프가 아니라** Testcontainers 또는 임시 컨테이너에 작은 테스트 덤프를 만들어 검증.

### GitHub Actions CI
- `.github/workflows/ci.yml`: push(main, task/**)와 PR에서
  - backend: JDK 25(Temurin), Gradle 캐시, `./gradlew clean check`(Testcontainers는 ubuntu-latest의 Docker 사용).
  - frontend: Node(저장소가 쓰는 버전, package.json engines나 .nvmrc 확인), `npm ci`, `npm test -- --run`, `npm run lint`, `npm run build`.
  - E2E(쓰기 시연)는 CI에서 돌리지 않는다(카카오 키·실데이터 필요). 
  - 비밀값 사용 없음. 공개 저장소라 무료.
- README에 CI 배지.
- 로컬에서 워크플로 YAML 문법 확인(가능한 도구가 없으면 구조를 꼼꼼히 확인하고 보고). 실제 Actions 실행 확인은 메인이 push 후 한다.

## 완료 조건 (각 작업 공통)
- `cd backend; .\gradlew.bat clean check` 통과(현재 261개 + 추가), 골든 diff 0. (ops는 백엔드를 건드리지 않으면 생략 가능)
- `cd frontend; npm test -- --run`, `npm run lint`, `npm run build` 통과(현재 98개 + 추가).
- 보고: 커밋, 바꾼 파일, 임의로 정한 값 목록, 테스트 개수, 남은 위험.
