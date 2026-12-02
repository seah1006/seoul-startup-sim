# TASK-011: REVIEW-2 지적 6건 수정 (발표 2026-12-14 전 정리)

- 사용자 승인(2026-12-02): REVIEW-2(`docs/reviews/REVIEW-2.md`, 상세 `REVIEW-2A.md`)의 P1 중 아래 6건을 고친다. 끝나면 main 병합·배포.
- 브랜치 `task/TASK-011`, worktree `C:\Users\my\dev\sss-011`. 메인 저장소(`C:\Users\my\dev\seoul-startup-sim`)와 공개 서버는 건드리지 않는다.
- 공통 규칙
  - Flyway: 배포된 V1~V14_2는 **절대 수정 금지**. DB 변경은 새 파일 `V14_3__review2_fixes.sql` 하나로(필요하면 V14_4).
  - 재현성: 골든 테스트 바이트 동일 유지(`backend/src/test/resources` 골든 파일 변경 금지). 새 난수 스트림 추가 금지.
  - 메인 DB(5433)에 쓰지 않는다. 테스트는 Testcontainers.
  - 실제 상호·브랜드 금지, 문구는 존댓말 서술체, 짧게.
  - 커밋은 항목별로 나눠도 되고 한 번에 해도 된다. push 금지.

## 1. 외상 사건 문구와 실제 금액 불일치 (REVIEW-2 #5)
- `MI_CREDIT_TAB` 설명은 "80만 원 정도"인데 실제 효과는 -20만(1번), -12.5만(2번). V14_3에서 설명을 실제 금액과 맞게 고친다(금액을 빼도 됨).
- 같은 계열 서사 불일치도 확인해서 숫자가 틀린 것만 고친다: `MI_STUDENT_DISCOUNT` "10% 깎아" ↔ 원가 +0.5%p, `MI_RAINY_SEASON` 성공문 "포장 10% 할인". 화면에 같이 보이는 숫자가 모순이면 수정, 서사상 자연스러우면 그대로 두고 이유를 보고.
- V14_1 헤더 주석의 범위("현금 ±50만~500만 원, MODIFIER ±2~10%")는 파일 수정 금지이므로 `docs/balance/EVENT_BALANCE_REPORT.md`에 실제 적용 범위를 한 줄 적는다.

## 2. 공짜 정답 선택지 2건 (REVIEW-2 #6)
- `MI_OFFICE_DINNER` 3번 "마감 시간은 지키겠다고 안내": 100% 성공, 현금 +20만·체력 +1, 손해 없음 → 대가를 붙인다(예: 인맥 -1 또는 현금 보상 제거). 
- `MD_FOOT_TRAFFIC_DOWN` 2번 "남은 동네 단골에 집중": 100% 성공, 능력치만 오름 → 소액 현금 비용 또는 방문객 -1% 1분기 수정치 등.
- 원칙: 각 선택지에 장단점이 분명할 것. 효과 크기는 기존 MINOR 범위 안에서.
- 바꾼 뒤 기존 밸런스 시뮬레이터로 V14 기준치와 비교해 `docs/balance/EVENT_BALANCE_REPORT.md`에 짧게 추가: 전체 생존율(기준 59.93%), 선택 없는 분기 비율(8.33%), 목표 5종 달성률(61/37/25/50/9%). 크게(±3%p 이상) 움직이면 보고.

## 3. 2호점 목표 판정 시점 (REVIEW-2 #2)
- 지금은 `MissionRepository.evaluate`가 분기 진행(AdvanceService) 경로에서만 불려서, 전환점에서 2호점을 연 직후 다음 정산 전에 매각하면 "미달성"으로 기록된다.
- 사건 선택(전환점 choice) 처리로 `games.shop_count`가 바뀌는 경우에도 같은 트랜잭션에서 목표를 판정한다. 달성 분기(`mission_achieved_turn`)는 그 선택이 일어난 분기.
- 매각·폐업 엔딩 기록(game_records)에 달성 여부가 정확히 남는지 테스트로 확인.

## 4. V14 이전 엔딩 기록 표시 (REVIEW-2 #4)
- V14가 `game_records.mission_code DEFAULT 'SURVIVE_3Y'`, `mission_achieved DEFAULT false`로 기존 행을 채워서, 목표 개념이 없던 기록이 랭킹·공유 페이지에 "3년 버티기 · 미달성"으로 보인다.
- 기존 기록을 "목표 없음(개편 전 기록)"으로 구분하고 화면(랭킹 `Rankings.tsx`, 공유 `share/game.html`, 엔딩 요약)에서 "미달성" 대신 표시하지 않거나 "목표 없음"으로 보이게 한다.
- 구분 방법은 구현자가 고르되 근거를 보고: 예) `games.settings`에 `event.minor.enabled`가 없는 게임(=V14 전 생성)으로 식별해 V14_3에서 `mission_code`를 NULL로(제약 조정 포함) 바꾸거나 별도 플래그. 새로 끝나는 게임은 지금처럼 동작해야 한다.
- API 응답 형태가 바뀌면 `docs/api/API_CONTRACT.md`를 갱신(버전 올림)하고 프론트 타입도 맞춘다.

## 5. 프론트 목(mock) 데이터 불일치 (REVIEW-2 #3)
- 목 모드의 `AREA_TOP3` target 3 → 5. 목표 설명·targetLabel·진행 라벨을 백엔드 `Mission.java`/`Mission.label`과 같게(예: "1 / 2곳", "3 / 12분기").
- 창업 직후(첫 정산 전) 사건을 대기시키는 목 동작 제거(백엔드는 정산 뒤에만 사건 생성).

## 6. 관리자 사건 편집 검증 (REVIEW-2 #8, #7 포함)
- `EventDefinitionValidator`: `source=DATA`이면 `tier=MINOR`여야 하고, `conditionExpr`가 DATA 변수(`area.*`)를 최소 하나 비교해야 하며, 문구에 쓴 `{area.X}` 토큰(`quarterLabel` 제외)은 모두 조건에 있는 변수여야 저장된다. 위반 시 기존 검증 오류 형식으로 거절.
- 반응·순간 문구(reaction/moment 템플릿)는 DATA 토큰을 렌더링하지 않으므로 `{area.*}` 토큰을 쓰면 검증에서 거절.
- 기존 시드 DATA 사건 9개가 새 규칙을 모두 통과하는지 테스트로 확인. 기존 테스트 `adminTierAndSourcePersistAndInvalidEnumsAreRejected`처럼 MAJOR→DATA 저장 성공을 기대하는 테스트는 새 규칙에 맞게 고친다.

## 7. 테스트 (REVIEW-2 #9 중 이번 변경과 닿는 것)
- `/api/missions` HTTP 응답, 잘못된 missionCode로 게임 생성 시 400, 매각 경로 목표 판정, 위 1~6 각각의 회귀 테스트.

## 완료 조건
- `cd backend; .\gradlew.bat clean check` 전체 통과(기존 246개 + 추가). 골든 파일 diff 0.
- `cd frontend; npm test` 전체 통과(기존 91개 + 추가), `npm run lint`, `npm run build` 통과.
- 보고: 커밋 목록, 바꾼 파일, 항목별 무엇을 어떻게 고쳤는지 3줄 이내, 밸런스 재측정 수치, 테스트 실행 결과(개수), 남은 위험.
