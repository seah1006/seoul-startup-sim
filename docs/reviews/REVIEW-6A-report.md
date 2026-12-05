# REVIEW-6A: TASK-014-report 1단계 규칙 리뷰

- 대상: `task/TASK-014-report`, `git diff 8d8e3bf..HEAD` (7c13d5f 문서, e1480f1 수정)
- 기준: `docs/REVIEW_GUIDE.md`, `docs/tasks/TASK-014.md` R 절(미커밋), `docs/api/API_CONTRACT.md` v1.6
- 방식: 읽기 전용 정적 리뷰. 테스트·빌드는 실행하지 않았다(지시). 테스트 통과 여부는 이 문서가 보장하지 않는다.

## 결론

**병합 가능. P0 0개, P1 0개, P2 5개.**
null/0 규칙이 SQL, 계약, 프론트 세 곳 모두에서 맞다. 매출 추정 조건과 `salesEstimated` 의미는 바뀌지 않았고, 게임 결산·사건 경로는 이 쿼리를 쓰지 않아 영향이 없다. P2는 테스트를 더 촘촘하게 하는 것과 표시 형식 정리 정도다.

## 항목별 확인 결과

| 확인 항목 | 결과 | 근거 |
|---|---|---|
| LEFT JOIN 행 부재 → null | 맞음 | `CatalogService.java:39-41`에서 `coalesce(...,0)` 제거. `area_stores_q_active` 행이 없으면 `t.*`가 모두 NULL이라 네 필드 모두 null |
| 원자료 0 → 0 | 맞음 | 컬럼이 `bigint`(V3:25-31)라 0이 그대로 정수 0으로 직렬화된다 |
| 개별 필드 NULL 독립 처리 | 맞음 | 필드마다 `t.<col>`을 그대로 내보내므로 franchise만 NULL인 행은 franchise만 null |
| 점포 행 없을 때 매출 추정 금지 | 맞음 | `round(d.per_store*t.store_count)`는 원래 coalesce 전의 `t.store_count`를 썼고 바뀌지 않았다. 행이 없으면 곱이 NULL이라 추정 없음 |
| `salesEstimated` 의미 | 불변 | `:43` 식 그대로. 점포 0곳 + 자치구 평균 있음 → 추정 0, `true`(이전과 같고 계약 v1.6에 명시) |
| 결과 행 범위 | 불변, 계약과 일치 | `:48` `WHERE t.area_code IS NOT NULL OR x.area_code IS NOT NULL`. 계약에 "점포 또는 매출 원자료 행이 있는 업종만" 추가 |
| 계약 v1.6 | 맞음 | 머리말 v1.6과 절 제목 "(v1.6, TASK-014)" 일치, 들여쓰기 오류(`floatingPopulationTopPct` 줄)도 함께 고침 |
| 창업 카드(ShopSetup) | 맞음 | `reportedShopCount` 제거, `?? null`만 사용. 조건을 `metric &&`에서 `report &&`로 바꿔 업종 행이 없을 때도 "자료 없음" 카드가 뜬다(의도된 동작, 테스트 있음) |
| 상권 비교(AreaComparison) | 맞음 | `metric?.storeCount ?? missing`. 행이 없거나 null이면 null → "자료 없음", 0은 "0곳" |
| 차이 계산 | 둘 다 숫자일 때만 | `getDifference`(`AreaComparison.tsx:65-76`)는 null이 하나라도 있으면 null, 숫자 둘일 때만 `b - a`. 이번 diff에서 바뀌지 않음 |
| 목 데이터 | 맞음 | CS100001 = 전부 0, 추정 0(`salesEstimated: true`), CS100002 = 점포 필드 null + 실측 매출(`false`). 계약 의미와 맞다 |
| 유동인구 방어 유지 | 유지 | `reportedPopulationRank`는 그대로, 비교 테스트에서 "원자료 null + 1%" 케이스를 계속 검증 |
| 다른 경로 영향 | 없음 | `CatalogService.report`는 `CatalogController`와 테스트에서만 호출. 게임 결산·사건 조건(`EventContextFactory`, `MarketDataRepository`, `WeeklyConditions`, `NeighborhoodEventService`)은 `area_stores_q`를 직접 읽고 이번 diff에서 바뀌지 않음. `GameIntegrationTest:170`은 `quarterSales`만 검증 |
| 절대 규칙(P0 1~9) | 위반 없음 | 마이그레이션·골든 리소스·난수·비밀값 변경 없음 |
| 지운 테스트 | 정당 | 삭제된 두 테스트는 "0이면 숨김"이라는 TASK-013-area 동작을 검증하던 것으로, R 절이 이 로직 제거를 지시했다. 같은 화면을 null/0/혼합 케이스로 다시 검증하는 테스트로 대체됨 |

### 테스트가 실제로 검증하는 것

- 백엔드 `CatalogIntegrationTest.reportDistinguishesMissingFromZero`: HTTP JSON 직렬화까지 확인한다.
  - 행 없음(CS100001: 매출 행만) → 네 필드 null, 실측 0원·`salesEstimated=false`
  - 원자료 0(CS100002) → 네 필드 정수 0, 추정 0원·`salesEstimated=true`
  - 혼합(CS100003: 점포 2, franchise NULL) → 필드별 독립
  - 점포 행 없음 + 매출 행 NULL + 자치구 평균 있음(CS100004) → 추정하지 않음(`quarterSales` null, `false`)
  - 한 상권 안에 null 업종과 0 업종이 섞여 있다
- 프론트 `reviewUi.test.tsx`: 창업 카드에서 null/null, 0/0, 0/null, null/0, 업종 행 없음 5가지
- 프론트 `areaComparison.test.tsx`: 10 vs 0(차이 -10곳), 0 vs 0(차이 0곳), 10 vs null(차이 자료 없음), 전부 null

## 발견 사항

[P2] deploy/deploy_server.ps1:18-21 — 배포 중 짧은 구간에 새 프론트와 구 API가 함께 돈다
  근거: `frontend/dist`는 Caddy에 bind mount(`docker-compose.serve.yml:54`)돼 압축을 풀면 바로 바뀌고, 앱은 그다음 `up -d --force-recreate`로 재생성된다(기동 약 53초, DEPLOY.md). 그 사이 구 API는 행이 없어도 0을 주므로 새 프론트가 "0곳"으로 보인다. 반대 조합(구 번들 캐시 + 새 API)은 구 `reportedShopCount`가 null을 처리하므로 안전하다. 또 jar만 이전 버전으로 되돌리는 수동 롤백을 하면 같은 오표시가 계속된다.
  제안: 이번 변경은 그대로 두고, 병합·배포 보고에 "롤백할 때는 jar와 dist를 함께 되돌린다"는 한 줄을 남긴다. 구간이 짧고 데이터 손상이 없어 코드 수정은 필요 없다고 본다.

[P2] backend/src/test/java/com/seah/startupsim/CatalogIntegrationTest.java:138-141 — 혼합 행의 다른 필드는 검증하지 않음
  근거: CS100003 행은 `opening_rate NULL`, `closing_rate 0`으로 넣었지만 `storeCount`, `franchiseCount`만 단언한다. 한 행 안에서 비율 null과 0이 독립인지, 자치구 평균이 없을 때 `quarterSales`가 null인지는 검증하지 않는다.
  제안: `partial.path("openingRatePct").isNull()`, `partial.path("closingRatePct")`가 0, `partial.path("quarterSales").isNull()`을 추가한다.

[P2] frontend/src/test/reviewUi.test.tsx:23-59 — 추정 매출 0원 표시를 화면에서 검증하지 않음
  근거: 계약 v1.6은 "추정치 0도 `salesEstimated=true`"를 명시했지만 프론트 테스트의 `quarterSales`는 항상 null이다. 창업 카드와 비교 화면에서 `0`이 "자료 없음"으로 잘못 바뀌지 않고 "0원 추정치"로 보이는지 확인하는 케이스가 없다(현재 코드는 `== null` 비교라 올바르게 보일 것으로 읽힌다).
  제안: `quarterSales: 0, salesEstimated: true` 케이스를 하나 추가해 금액과 "추정치" 표시를 단언한다.

[P2] frontend/src/pages/ShopSetup.tsx:199,203 — 점포 수에 천 단위 구분이 없음
  근거: 창업 카드는 `${storeCount}곳`, 비교 화면은 `toLocaleString('ko-KR')`(`AreaComparison.tsx:17`)를 쓴다. 1,000곳 이상이면 두 화면 표기가 다르다. 이번 diff 전부터 있던 차이다.
  제안: `AreaComparison`의 `count`를 공용으로 빼서 같이 쓴다(별도 작업으로 해도 된다).

[P2] frontend/src/api/mock/index.ts:756-769 (업종 map 756~767행) — 목 데이터에 "업종 행 없음"과 "필드 하나만 null" 케이스가 없음
  근거: 목 모드로 화면을 볼 때 전부 null(CS100002), 전부 0(CS100001)만 볼 수 있다. 프랜차이즈만 null인 경우, 업종이 `industries`에서 빠진 경우는 테스트 spy로만 확인된다.
  제안: 필요하면 업종 하나를 목록에서 빼거나 franchise만 null인 업종을 하나 넣는다. 실제 응답 형태와는 이미 맞으므로 우선순위는 낮다.

## 참고 (발견 사항 아님)

- `docs/tasks/TASK-014.md`가 아직 커밋되지 않았다(`??`). 병합 때 메인이 함께 커밋할지 결정한다.
- 이 리뷰는 테스트를 돌리지 않았다. 병합 전 `gradlew clean check`와 `npm test/lint/build` 결과는 따로 확인해야 한다.
