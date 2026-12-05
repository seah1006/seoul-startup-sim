# REVIEW-6B 콘텐츠 버전 변경 검토 (8d8e3bf..HEAD)

## 결론
**치명적(HIGH) 결함은 찾지 못했다.** 핵심 설계(게임이 만들 때의 버전을 끝까지 쓴다)는 코드 상 성립한다. 다만 운영 안전성 쪽 MEDIUM 5건이 남는다. 코드·마이그레이션·diff만 읽었고 테스트는 실행하지 않았다(읽기 전용). 행 번호는 diff 기준 근사치다.

| 등급 | 개수 |
|---|---|
| HIGH | 0 |
| MEDIUM | 5 |
| LOW | 6 |

## 의심 질문별 답
- **엔진이 현재 테이블을 읽는 곳**: 게임 진행 경로(EventEngine, NeighborhoodEventService, TurningPointService, EventContextFactory)에서는 못 찾았다. 정의 테이블(turning_points 등)을 읽는 곳은 EventDefinitionRepository.raw()와 그 호출자(관리자 화면, ContentVersions.publish, 부팅 진단)뿐이다. EventContextFactory의 이력 조회는 JOIN을 없애고 payload의 code를 쓴다.
- **관리자가 선택지를 지우면 옛 게임**: 선택지는 발생 시점 payload에 통째로 얼어 있고 choose()는 payload에서 찾으므로 안전하다. 부작용은 아래 LOW-1.
- **동시 저장**: save/toggle이 첫 작업으로 `LOCK TABLE content_versions SHARE ROW EXCLUSIVE`를 잡아 저장끼리 직렬화한다. 번호 부여와 커밋 순서가 일치해 `max(id)`가 최신이다. 문제 없음(LOW-5 참고).
- **저장 중 실패**: 정의 수정과 publish가 같은 트랜잭션이라 함께 롤백된다. 캐시는 afterCommit에서만 채우고, 불변 행이라 오염되지 않는다. 문제 없음.
- **같은 시드 두 게임**: ChallengeCopy가 content_version_id를 복사하고 주간 도전도 생성 시 고정되므로 도전/주간은 같은 버전을 쓴다. 단 사용자가 같은 candidateSeed로 일반 게임을 따로 만들면 최신 버전을 받아, 저장이 사이에 있었으면 결과가 다를 수 있다(LOW-4).

## 발견 사항

[MEDIUM] backend/src/main/java/db/migration/V17_1__pin_initial_content.java:14-30 — 마이그레이션이 현재 애플리케이션 클래스(EventDefinitionRepository, EventDefinitionValidator, ContentVersions)에 의존한다
- 근거: 이 클래스들의 SELECT가 turning_points 등의 현재 컬럼을 읽는다. 이후 마이그레이션(V18+)이 해당 컬럼을 바꾸거나 지우면, 빈 DB 새 구축 시 V17.1이 그 전 단계 스키마에서 최신 코드를 실행해 실패한다. 검증기 규칙이 바뀌면 백필 결과(playable)도 달라진다.
- 제안: V17.1 안에 당시 스키마용 SQL과 필요한 최소 검증을 고정 복사하거나, 순수 SQL(jsonb_build_object)로 초기 스냅샷을 만든다. 최소한 이 의존을 주석과 테스트로 박아 둔다.

[MEDIUM] backend/src/main/java/db/migration/V17_1__pin_initial_content.java:17 — games, weekly_challenges에 ACCESS EXCLUSIVE를 트랜잭션 끝까지 유지하면서 전체 행 UPDATE와 SET NOT NULL 검증까지 한다
- 근거: 잠금 동안 모든 게임 읽기·쓰기가 멈춘다. 기간은 행 수에 비례하고 UPDATE는 행마다 새 튜플을 만든다(테이블 팽창). 진행 중 게임이 많을수록 길어진다. 현재 규모가 작으면 실제 영향은 작다(규모는 확인하지 못함).
- 제안: 배포 시점 점검 창에서 실행하거나, DEFAULT 상수 대신 `ADD COLUMN ... DEFAULT <초기id>`를 쓰고 NOT NULL은 `CHECK ... NOT VALID` 후 VALIDATE 방식으로 나눈다. 행 수를 사전에 확인한다.

[MEDIUM] backend/src/main/java/com/seah/startupsim/web/AdminEventService.java:60-66, ContentVersions.java:~50 — 저장·토글마다 전체 콘텐츠 사본을 새 행으로 쌓고, 정리·중복 제거가 없다
- 근거: publish()는 3종 정의 전체(비활성·오류 포함)를 jsonb로 저장한다. 내용이 같아도 토글/저장마다 한 행이 늘고, `games`/`weekly_challenges`가 ON DELETE RESTRICT로 참조하므로 쓰이는 행은 지울 수도 없다. 정의가 수백 건이면 행당 수백 KB~가 될 수 있다(크기는 측정하지 못함).
- 제안: 직전 버전과 해시가 같으면 새 행을 만들지 않는다. 어떤 게임·주간도 참조하지 않는 옛 버전(최신 제외)을 정리하는 작업을 둔다. 버전당 크기를 모니터링한다.

[MEDIUM] backend/src/main/java/com/seah/startupsim/game/ContentVersions.java:16, ~58-72 — 캐시 4개 제한과 진행 중 게임의 버전 분산이 맞물려 분기마다 전체 JSON을 DB에서 읽고 파싱할 수 있다
- 근거: 진행 중 게임이 5개 이상의 서로 다른 버전에 흩어지면 LRU가 계속 밀려난다. 미스마다 `snapshot::text` 전체 조회와 Jackson 파싱이 일어나고, 동시 미스는 중복 로드를 허용한다. 또 afterQuarter가 이제 `games.game()`을 조기 return 앞에서 호출해 추가 조회가 한 번 늘었다.
- 제안: 크기를 메모리(바이트) 기준으로 두거나 4를 설정값으로 낸다. 버전 수와 진행 중 게임 분포를 보고 값을 정한다. 캐시 크기는 코드 주석대로 임의 지정 값이다.

[MEDIUM] backend/src/main/java/com/seah/startupsim/game/EventContentDsl.java:전체 — 검증기(EventDefinitionValidator)와 별개의 두 번째 해석기라 규칙이 어긋날 수 있다
- 근거: 저장 시에는 검증기가, 실행 시에는 EventContentDsl이 같은 JSON을 해석한다. 검증기에 새 효과 타입이나 연산자를 추가하고 EventContentDsl을 빠뜨리면, 저장·게시는 통과하고 새 게임이 그 분기에서 `IllegalStateException`으로 실패한다. 이 예외는 사건 단위로 격리되지 않아 해당 게임의 턴 진행이 막힐 수 있다. 현재 diff 시점에는 case 목록이 일치하는 것으로 보았다.
- 제안: publish 직후(또는 테스트에서) 모든 playable 정의를 EventContentDsl로 한 번 파싱해 보는 검사를 넣는다. 타입 목록을 한 곳(enum)에서 공유한다.

[LOW] backend/src/main/resources/db/migration/V17__content_versions.sql:17 — chosen_option_id의 외래키를 없앴다
- 근거: 관리자가 선택지를 지우면 옛 게임의 chosen_option_id가 존재하지 않는 id를 가리킨다. 자바 코드에서 이 컬럼을 JOIN하는 곳은 찾지 못해 당장은 안전하다. 반대로 잘못된 값이 들어가는 것을 DB가 막지 못한다(choose()가 payload로 검증하긴 한다).
- 제안: payload 안의 optionId를 정본으로 문서화하고, 컬럼 주석을 단다. 필요하면 content_versions를 통한 존재 검증 쿼리를 둔다.

[LOW] backend/src/main/java/com/seah/startupsim/game/EventContextFactory.java:91-95 — 이력 조회가 payload->>'code' 집계로 바뀌어 `game_turning_points_history_idx(game_id, turning_point_id, turn)`를 code 기준으로는 못 쓴다
- 근거: 게임당 행이 적어 영향은 작다. 오래된 행에 payload.code가 없으면 이력이 비는데, pending() 파싱이 code를 요구하는 점으로 보아 있을 가능성은 낮다(옛 데이터는 확인하지 못함, 추측).
- 제안: 필요 시 `(game_id, (payload->>'code'))` 인덱스. 옛 행 payload 존재 여부를 운영 DB에서 한 번 확인한다.

[LOW] backend/src/main/java/com/seah/startupsim/game/EventDefinitionRepository.java:~143-150 — 관리자 통계 recentFires는 turning_point_id(현재 정의 id)로 센다
- 근거: 정의 행은 삭제되지 않아 id가 유지되지만, 버전별로 같은 정의의 rev가 다를 수 있다. 통계는 "정의 id" 단위로만 보이고 버전 구분이 없다. 문제는 아님.
- 제안: 필요하면 definition_rev별 집계를 추가.

[LOW] GameService.java:62-64, ChallengeCopy.java:59-63 — 같은 시드의 일반 게임 두 개는 생성 시점의 최신 버전을 쓴다
- 근거: 같은 candidateSeed라도 사이에 관리자가 저장하면 사건이 달라진다. 도전/주간은 복사하므로 같다. 화면 문구에도 "같은 조건 도전"만 고정이라고 적혀 있어 의도로 보인다. 엔진 외 입력(지역 데이터, 설정 스냅샷 밖의 값)이 계속 라이브로 읽히는지는 이번 범위에서 전수 확인하지 못했다.
- 제안: 결과 비교 기능이 있다면 버전 id를 함께 노출한다.

[LOW] ContentVersions.java:~38 — 직렬화 락은 관리자 경로에서만 잡힌다
- 근거: 정의 테이블을 AdminEventService 밖에서 바꾸는 코드(시드, 수동 SQL)는 락도 publish도 하지 않으므로 그 변경은 새 게임에 반영되지 않는다. latest_content_version_id()가 max(id)에 의존하므로 외부에서 content_versions에 직접 INSERT해도 순서가 깨질 수 있다.
- 제안: 정의 변경 경로는 AdminEventService 하나뿐임을 코드·문서에 명시한다. 시드 갱신 경로가 있다면 publish를 호출한다.

[LOW] V17__content_versions.sql / V17_1 — V17과 V17.1이 별도 트랜잭션이라 중간 실패 시 content_version_id가 NULL 허용인 채 남는다
- 근거: Flyway 실행 순서상 앱 기동 전에 둘 다 끝나야 하므로 정상 경로에서는 노출되지 않는다. V17.1이 실패하면 앱이 기동되지 않는 쪽으로 안전하게 실패한다(추측: 재시도로 복구 가능).
- 제안: 배포 전 스테이징에서 진행 중 게임이 있는 DB 복제본으로 V17~V17.1을 한 번 돌려 본다.

## 잘 된 점
- 저장 트랜잭션 안에서 락→검증→수정→publish 순서가 일관되고, 롤백 시 캐시가 오염되지 않게 afterCommit을 썼다.
- 도전 복사와 주간 도전이 콘텐츠 버전을 함께 복사한다.
- 선택지 id를 발행 시 정의와 함께 스냅샷에 넣어, 지운 선택지의 옛 게임이 영향받지 않는다.
- 게임 생성 INSERT 3곳 모두 content_version_id를 처리하고, DB DEFAULT로 구버전 앱의 INSERT도 NULL이 되지 않는다.

## 확인하지 못한 것
- 테스트 실행 결과, 운영 DB의 게임 수·정의 수·스냅샷 크기, docs/api/API_CONTRACT.md 변경 여부.
