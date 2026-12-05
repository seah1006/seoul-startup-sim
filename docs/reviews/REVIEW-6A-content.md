# REVIEW-6A-content: TASK-014 K 사건 콘텐츠 버전 고정 (1단계 규칙 리뷰)

- 대상: `task/TASK-014-content`, `git diff 8d8e3bf..HEAD` (263059f, 97ceecb)
- 기준: `docs/REVIEW_GUIDE.md`, `docs/tasks/TASK-014.md` K 절, `docs/api/API_CONTRACT.md`, `docs/reviews/REVIEW-5.md`
- 방식: 읽기 전용(코드 수정·테스트 실행 없음). 백엔드 274개 통과는 메인이 확인.

## 결론

**P0 0건, P1 4건, P2 8건 (총 12건).** 병합을 막을 재현성 결함은 찾지 못했다.

엔진이 콘텐츠를 읽는 경로(전환점·반응·순간 후보, optionIds, 발생 횟수·최근 발생·마지막 해결 사건 코드)는 모두 고정 버전이나 `game_turning_points.payload`로 바뀌었다. `src/main`에서 엔진 경로가 라이브 정의 테이블을 읽는 곳은 남아 있지 않다(아래 "확인한 것" 참조).

다만 배포 전에 두 가지를 확인해야 한다.
1. V17_1(Java 마이그레이션)이 `java -jar app.jar`에서 실제로 실행되는지(P1-1). 이 마이그레이션이 조용히 건너뛰어지면 모든 게임의 분기 진행이 깨진다.
2. 앞으로 SQL 마이그레이션으로 사건 내용을 조정하면(V12·V14_x에서 해 온 방식) 새 게임에 반영되지 않는다(P1-2).

---

## P1

### [P1] backend/src/main/java/db/migration/V17_1__pin_initial_content.java:13 — 배포 jar에서 Java 마이그레이션이 잡히는지 검증되지 않음 (확인 필요)
- 근거: 배포는 `bootJar`를 `java -jar /app/app.jar`로 실행한다(`deploy/docker-compose.serve.yml:23`). 클래스는 `BOOT-INF/classes/db/migration/`에 들어가고, Flyway가 Spring Boot 중첩 jar(`jar:nested:` URL)에서 Java 마이그레이션을 스캔해야 한다. 테스트(274개)와 CI는 압축을 푼 클래스 디렉터리에서 돌기 때문에 이 경로를 증명하지 못한다. 경로 `db/migration`, 패키지 `db.migration`, 이름 `V17_1__` 규칙 자체는 맞다.
- 이것이 중요한 이유: Flyway가 V17_1을 찾지 못해도 오류가 나지 않는다(17까지만 적용된 것으로 끝난다). 그러면 `content_versions`가 비어 `latest_content_version_id()`가 NULL을 돌려주고, 컬럼은 NULL 허용으로 남는다. 새 게임은 `content_version_id = NULL`로 생성되고 `GameRepository`의 `getLong`이 0을 돌려주어 `ContentVersions.get(0)`에서 `EmptyResultDataAccessException`이 난다. 결과적으로 **모든 게임의 분기 진행이 500**이 된다(기존 게임도 NULL 그대로).
- 제안: 배포 전에 `bootJar` → 빈 PostGIS(docker)에 `java -jar`로 띄운 뒤 `SELECT version, type, success FROM flyway_schema_history WHERE version='17.1'` 결과가 `JDBC, true`인지 본다. 방어책으로 둘 중 하나를 고른다. (a) 기동 시 `content_versions`가 비었거나 `games.content_version_id`가 NULL 허용이면 실패시키는 체크, (b) V17_1을 SQL로 바꾸기(P1-3과 같이 해결된다).

### [P1] backend/src/main/java/com/seah/startupsim/game/ContentVersions.java:47 — SQL 마이그레이션으로 바꾼 사건 내용이 새 게임에 반영되지 않음
- 근거: 새 버전은 관리자 저장·토글(`AdminEventService.java:64,101`)에서만 게시된다. 그런데 사건 밸런스·문구 조정은 지금까지 SQL 마이그레이션으로 해 왔다(`V12__event_tuning.sql` 14문, `V14_1` 190문, `V14_2` 1문, `V14_3` 4문). `EventBalanceSimulationTest`도 `UPDATE turning_points ...` 구문을 파싱해 이 관행을 전제로 한다. V17 이후 같은 방식으로 마이그레이션을 추가하면 라이브 테이블만 바뀌고 `latest_content_version_id()`는 옛 버전을 가리킨다. 관리자 화면에는 새 값이 보이는데 새 게임은 옛 내용을 쓰고, 다음 관리자 저장 때 갑자기 한꺼번에 반영된다. 이를 알려 주는 경로도 없다(`validateAll`은 편집 원본만 로그로 남긴다).
- 제안: 기동 시(`ApplicationReadyEvent`) 라이브 문서와 최신 버전 문서를 비교한다. 다르면 `lockPublishing()` + `publish()`로 자동 게시하거나, 최소한 ERROR 로그와 헬스 경고를 남긴다. 자동 게시를 택하면 "콘텐츠 변경 마이그레이션은 배포 직후 새 버전이 된다"를 TASK·REVIEW_GUIDE에 규칙으로 적는다. 단점: 자동 게시는 부팅마다 문서 비교 비용(정의 약 110개 직렬화)이 든다. 미미한 수준이다.

### [P1] backend/src/main/java/db/migration/V17_1__pin_initial_content.java:20 — 마이그레이션이 계속 바뀌는 앱 코드에 의존하고 체크섬이 없음
- 근거: V17_1은 `EventDefinitionRepository`(SELECT 문), `EventDefinitionValidator`, `ContentVersions.publish()`, `Definition`/`Entry`/`Document` 레코드 구조를 그대로 호출한다. 이 클래스들이 나중에 바뀌면 다음 두 문제가 생긴다.
  1. 새 DB(CI, 새 서버, 복구 리허설)에서 V17_1이 만드는 "초기 버전"의 내용·JSON 구조가 파일 변경 없이 달라진다.
  2. SELECT가 V18 이후에 생긴 컬럼을 참조하면 V17 시점 스키마에서 마이그레이션이 실패한다.
  Java 마이그레이션은 `getChecksum()`을 재정의하지 않으면 체크섬이 null이라 Flyway validate도 잡지 못한다. 이미 적용된 운영 DB에는 영향이 없다. 하지만 REVIEW_GUIDE 절대 규칙 3("배포된 마이그레이션은 수정하지 않는다")의 취지가 실질적으로 우회된다.
- 제안: V17_1에 필요한 SELECT와 문서 조립(검증 포함)을 마이그레이션 클래스 안에 복사해 동결하거나, SQL(`jsonb_build_object`/`jsonb_agg`)로 다시 쓴다. 검증을 SQL로 옮기기 어렵다면, "V16 시점에 사용 가능(enabled AND 유효)"인 결과는 운영 DB에서 이미 정해져 있으므로 초기 문서에서는 enabled만 쓰고, 무효 정의는 별도 목록으로 기록하는 방식도 가능하다(확인 필요: 운영 DB에 현재 무효 정의가 있는지). 최소한 `getChecksum()`을 고정값으로 반환하고, 클래스 주석에 "이 마이그레이션이 참조하는 클래스를 바꿀 때 새 DB 마이그레이션 테스트 필수"라고 적는다.

### [P1] backend/src/test/java/com/seah/startupsim/game/EventFlowIntegrationTest.java:200 — 재현 테스트가 반응·순간 고정과 "진행 중 게임의 이후 분기"를 직접 증명하지 못함
- 근거:
  - `weeklyKeepsOriginalContentAcrossAdminChanges`가 관리자 경로로 바꾸는 것은 전환점뿐이다(토글 1, 확률 0, 선택지 삭제). 반응·순간이 라이브 테이블을 읽도록 퇴행해도 이 테스트와 `challengeReplaysOriginal`은 통과할 수 있다.
  - 이 테스트는 A의 첫 분기만 편집 전에 진행한다. 이후 `play(a)`와 `play(b)`(246행)는 둘 다 편집 뒤에 돈다. 그래서 엔진이 라이브 테이블을 읽어도 두 게임은 같은 결과를 낸다. 편집 전후 차이를 증명하는 것은 첫 분기 비교(224행 부근)뿐이다.
  - `MinorEventContentTest`의 V17 테스트는 전환점 `judge`만 비교한다(반응·순간 목록은 `isEqualTo(v16Playable)`로 동등성만 확인).
  - 좋은 점: `challengeReplaysOriginal`은 원본을 끝까지 진행한 뒤 편집하므로, 같은 조건 도전 쪽 전환점 고정은 강하게 증명한다. 새 게임이 새 버전을 쓰는 것(252행 `fresh`)도 직접 검증한다.
- 제안: 주간 테스트를 "A를 끝까지 진행 → 관리자 편집(전환점 1개 끄기, 반응 1개·순간 1개의 조건/문구 변경) → B 진행 → 분기 결산·사건·반응·순간 문구·엔딩 동일"로 바꾸거나, 반응·순간을 바꾸는 단계를 하나 추가한다. 반응·순간 비교에는 `turn_results`의 반응·순간 필드를 포함한다.

---

## P2

### [P2] backend/src/main/java/com/seah/startupsim/game/EventContentDsl.java:20 — 옛 버전을 다시 검증하지 않는 정책의 위험
- 근거: 결정 자체는 타당하다. 옛 버전은 게시 당시 검증을 통과했고, 새 규칙으로 거절하면 진행 중 게임이 깨진다. 남는 위험은 다음과 같다.
  1. 앞으로 `EventContextFactory`에서 변수를 없애거나 이름을 바꾸면 `Comparison.matches`가 null에 대해 `false`를 반환한다(`EventDsl.java:41`). 그러면 옛 버전 게임의 판정이 **조용히** 바뀐다.
  2. 효과 타입을 지우면 `EventContentDsl.effects`가 `IllegalStateException`을 던져(55행) 그 게임의 분기 진행이 막힌다.
  3. 게시 당시 검증기에 버그가 있었다면 그 상태가 영구히 고정된다.
- 제안: REVIEW_GUIDE P0 재현성 항목에 "DSL 변수·효과·연산자는 추가만, 제거·의미 변경 금지(옛 콘텐츠 버전이 참조)"를 추가한다. 테스트로는 DB에 있는 모든 `content_versions`를 `EventContentDsl`로 파싱하고, 참조 변수가 `EventContextFactory`가 만드는 키 집합 안에 있는지 보는 스모크 검사를 둔다.

### [P2] backend/src/main/java/com/seah/startupsim/game/ContentVersions.java:58 — 캐시가 변경 가능한 `JsonNode`를 여러 게임·스레드에 공유함
- 근거: `Snapshot`의 `Definition.data()`는 `ObjectNode`이고, 캐시된 같은 인스턴스를 동시에 진행되는 여러 게임이 읽는다. 지금 엔진 경로는 노드를 변경하지 않는다(`fireFormula`는 새 노드에 자식 참조만 붙이고, `EventContextFactory.defaults`는 변수 맵만 채운다. 확인함). 하지만 누군가 `data()`에 `put`/`set`을 하면 다른 게임의 판정이 오염되고, 이는 재현성 P0급이 된다.
- 제안: 주석으로 불변 계약을 명시하고, 가능하면 테스트에서 캐시 적중 전후 문서의 `equals`를 단언한다. 비용이 크지 않다면 `Definition` 생성 시 읽기 전용 래퍼나 `deepCopy`를 쓴다.

### [P2] backend/src/main/resources/db/migration/V17__content_versions.sql:17 — `chosen_option_id` FK 제거 후 무결성 검사가 없음
- 근거: 제거는 필요했다. 원래 FK(`V8__events.sql:100`)는 `ON DELETE` 동작이 없어서, 선택된 선택지를 관리자가 삭제하면 저장이 실패했을 것이다. 고정 버전의 선택지 id는 라이브에서 지워질 수 있다(주간 테스트가 삭제된 id로 선택하는 것을 검증함). `bigserial`이라 id가 재사용되지 않으므로 식별자 의미는 유지된다. `src/main`에서 `chosen_option_id`를 읽는 곳은 선택 처리의 UPDATE(`TurningPointService.java:89`)뿐이고, 관리자 통계(`recentFires`)는 `turning_point_id`만 쓴다. 따라서 기존 쿼리·통계 영향은 없다. 다만 DB 차원에서 "선택 id가 그 발생의 payload 선택지 중 하나"라는 보장은 사라졌다. 이 규칙은 앱의 `TurningPointService` 검사에만 의존한다.
- 제안(선택): `CHECK (chosen_option_id IS NULL OR payload->'options' @> jsonb_build_array(jsonb_build_object('optionId', chosen_option_id)))`를 추가한다. 앞으로 선택지별 통계를 만들 때 `turning_point_options`와 JOIN하지 말고 payload를 쓰라는 주석을 남긴다.

### [P2] backend/src/main/resources/db/migration/V17__content_versions.sql (FK 유지) — `turning_point_id` FK 유지는 "전환점 행 영구 보존"을 전제로 함
- 근거: 고정 버전은 전환점 `id`를 담고, 발생 시 `game_turning_points.turning_point_id`로 INSERT한다. 운영에 삭제 경로가 없으므로 유지 판단은 타당하다(메인 확인). 하지만 앞으로 마이그레이션이 전환점을 지우거나 재시드하면, 그 전환점을 아직 발생시키지 않은 고정 게임이 발생 시점에 FK 위반으로 분기 진행 500이 된다. 97ceecb가 고친 테스트 실패(TRUNCATE 뒤 옛 버전이 사라진 id를 가리킴)가 바로 이 형태다.
- 제안: REVIEW_GUIDE·DESIGN에 "`turning_points`·`reaction_templates`·`moment_templates` 행은 삭제·재시드하지 않는다(끄기만). 고정 버전이 id를 참조한다"를 규칙으로 추가한다.

### [P2] backend/src/main/java/com/seah/startupsim/game/ContentVersions.java:18 — 저장 문서의 형식 버전이 없어 앞으로 구조 변경이 어려움
- 근거: `Document`/`Entry`/`Definition`을 Jackson으로 그대로 직렬화한다. 나중에 `Definition`에 필드를 추가하거나 바꾸면 옛 행을 역직렬화할 때 누락 필드가 null이 된다. 예를 들어 `optionIds`가 없으면 `Map.copyOf(null)`에서 NPE가 난다.
- 제안: 문서에 `"format": 1`을 넣고, 읽을 때 형식별로 해석한다. 아니면 "레코드 필드는 추가만, 기본값 처리 필수"를 주석으로 남긴다.

### [P2] backend/src/main/java/com/seah/startupsim/game/EventDefinitionRepository.java:90 — 라이브 사용 가능 목록 API(`turningPoints()/reactions()/moments()`)가 public으로 남음
- 근거: 지금 `src/main`에서는 호출하는 곳이 없고 테스트만 쓴다. 하지만 이름이 예전 엔진 API 그대로라, 이후 작업에서 엔진 코드가 실수로 라이브 테이블을 읽게 만들기 쉽다.
- 제안: 이름을 `liveForAuthoring...`처럼 바꾸거나 테스트 전용으로 옮긴다. 아니면 "`game` 패키지 엔진 클래스는 `EventDefinitionRepository`에 의존하지 않는다"는 간단한 아키텍처 테스트를 둔다.

### [P2] backend/src/main/java/com/seah/startupsim/game/ContentVersions.java:16 — 캐시 4개(임의 지정)와 저장 증가량
- 근거: 앱 힙은 `-Xmx256m`이다. 문서 하나는 정의 약 110개(전환점 60, 반응 36, 순간 12 수준)의 JSON 트리로, 추정치는 개당 수백 KB에서 1~2MB다. 4개면 수 MB라 안전하다. 주간 도전·같은 조건 도전·진행 중 게임이 5개 이상의 버전에 흩어지면 캐시 미스가 나서 분기마다 문서를 한 번 파싱한다. 1GB 서버 동시 사용자 규모에서는 문제없다. 관리자 저장마다 전체 사본이 한 행씩 늘어난다(TOAST 압축). 운영 편집 빈도를 감안하면 무시해도 된다.
- 제안: 그대로 둔다. 캐시 미스 비율을 보고 싶으면 DEBUG 로그나 메트릭 하나만 추가한다.

### [P2] docs/api/API_CONTRACT.md:439 — "관리자 수정은 재현 보장 범위 밖" 문구 정리 필요 (메인 병합 시)
- 근거: K 지시대로 계약 파일은 건드리지 않았다. 병합 때 바꿀 문장 제안: "사건 문구·판정 정의는 게임 생성 시점의 콘텐츠 버전으로 고정된다. 같은 조건 도전은 원본 게임의 버전, 주간 도전은 그 주 조건이 처음 생성될 때의 버전을 쓴다. 관리자 수정은 이후 새로 시작하는 일반 게임부터 적용된다."
- 제안: 주간 도전 절에도 같은 한 줄을 넣는다.

---

## 확인한 것 (문제 없음)

- **엔진 읽기 경로 전수**: `EventEngine.afterQuarter`(39행)가 `versions.get(game.contentVersionId())`로 전환점·반응·순간 후보를 받는다. `freeze`의 선택지 id는 `Definition.optionIds()`에서 온다(게시 시점 스냅샷). 발생 횟수·최근 발생(`EventContextFactory` 91행)과 마지막 해결 사건 코드(174행)는 `turning_points` JOIN 대신 `payload->>'code'`를 쓴다. `FrozenPoint`에는 최초 커밋(a6f32ce)부터 `code`가 있었고 code는 변경 불가라, 기존 행에서도 같은 값이다. `TurningPointService` 선택 처리와 `NeighborhoodEventService`는 검증기 대신 `EventContentDsl`을 쓴다. `src/main`에서 `turning_points`·`turning_point_options`·`reaction_templates`·`moment_templates`를 읽는 곳은 관리자·게시용 `EventDefinitionRepository`뿐이다.
- **`EventContentDsl`과 검증기의 의미 동등성**: 유효한 정의라면 조건(`Always`/`Group`/`Negation`/`Comparison`, 숫자는 `decimalValue`), 공식, 효과 7종의 생성 결과가 `EventDefinitionValidator`와 같다. 리터럴 타입을 변수 타입 대신 JSON 타입으로 정하지만, 검증기가 변수 타입과 JSON 타입이 일치하도록 강제하므로 결과는 같다. 정렬은 라이브 SELECT 순서(priority DESC, code)를 문서 배열 순서로 보존하고, jsonb 키 재정렬은 원래 라이브 경로에서도 같았다.
- **생성 경로**: 게임 INSERT는 `GameService`(최신), `ChallengeCopy`(원본 게임 또는 주간 조건의 `content_version_id` 복사, 두 Source 모두) 두 곳뿐이다. 주간 조건은 `WeeklyConditions`에서 최신 버전으로 저장한다.
- **관리자 원자성·동시성**: `toggle`/`save`는 첫 DB 작업으로 `LOCK content_versions IN SHARE ROW EXCLUSIVE`를 잡는다(자기 자신과 충돌하므로 직렬화된다). 같은 트랜잭션 안에서 갱신 후 게시하므로 id 순서가 커밋 순서와 같다. 게임 생성의 FK 확인(ROW SHARE)과는 충돌하지 않아 게임 생성이 막히지 않는다. 검증 실패나 예외가 나면 갱신과 게시가 함께 롤백된다. 동시 토글 테스트가 두 문서의 누적 상태를 검증한다.
- **캐시 오염**: `get`은 트랜잭션 안에서 `afterCommit`에만 캐시에 넣으므로, 롤백된 게시 행은 남지 않는다. `bigserial`은 롤백된 id를 재사용하지 않는다. LRU는 access-order `LinkedHashMap` + `pollFirstEntry`(Java 21+)로 올바르다.
- **V17/V17_1 운영 DB 안전성**: V17의 `ADD COLUMN`(NULL, 기본값 없음)은 테이블 재작성이 없다. V17_1은 `weekly_challenges, games`를 ACCESS EXCLUSIVE로 잠근 채 백필하고 `SET NOT NULL`·`DEFAULT`를 건다. 잠금 시간은 게임 행 수에 비례하며 현재 규모에서는 짧다(확인 필요: 운영 `games` 행 수). 배포가 컨테이너 교체 방식이라 옛 앱과 동시에 쓰지 않는다. PostgreSQL은 마이그레이션별로 트랜잭션을 거므로, V17_1이 실패하면 그 마이그레이션만 롤백되고 기동이 실패한다. 재기동하면 다시 시도한다. FK 이름 `game_turning_points_chosen_option_id_fkey`는 V8 인라인 정의의 기본 이름과 일치한다. 옛 jar로 롤백해도 Flyway 기본 `ignoreMigrationPatterns=*:future` 덕분에 기동되고, 옛 앱의 INSERT는 DEFAULT로 버전을 받는다(옛 앱은 라이브를 읽으므로 무해하다). 진행 중 게임은 V17 시점 라이브 상태(=V16 사용 시 검증 결과)로 고정되어 지금 동작과 같다. `MinorEventContentTest`가 V16 상태 DB → 17.1 적용으로 이를 검증한다.
- **97ceecb 픽스처 수정**: 테스트 의도를 약하게 만들지 않았다. 게임 생성을 픽스처 시드·게시 뒤로 옮겼다. `successBoundaryUsesFixedSeedDraw`는 선택지 공식을 수정 → 게시 → 생성 순서로 바꿔 수정 내용이 게임에 반영되도록 유지했다. `pendingSnapshotChoiceIdempotencyAndResume`의 편집 뒤 `publish()`는 "대기 스냅샷 유지" 검증을 그대로 두며, 고정 게임이라 오히려 조건이 엄격하다. `adminEditKeepsPendingSnapshot`은 관리자 서비스 경로(잠금+게시 포함)를 그대로 쓴다.
- **골든**: `src/test/resources/**golden**` 변경 없음. 배포된 마이그레이션(V1~V16) 변경 없음. 같은 기준점에서 갈라진 `task/TASK-014-report` 브랜치에는 새 마이그레이션이 없어 버전 충돌이 없다.
- `docs/DESIGN.md`는 이번 리뷰에서 콘텐츠 버전 관련 서술을 자세히 대조하지 않았다(확인 필요: 이벤트 엔진 절에 "매 분기 최신 정의를 읽는다" 같은 문장이 있으면 병합 때 갱신).
