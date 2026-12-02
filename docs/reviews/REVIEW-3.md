# REVIEW-3: TASK-011 (REVIEW-2 지적 6건 수정) 두 단계 리뷰 (2026-12-02)

- 범위: `c9e4bf9..f245745` (19개 파일). 수정 후 최종 `3aecb26`.
- 1단계(규칙 리뷰, `docs/REVIEW_GUIDE.md` 기준): Claude Opus, `REVIEW-3A.md` — P0 0, P1 2, P2 9
- 2단계(맥락 없는 리뷰): Gemini 4 Hydrogen, `REVIEW-3B.md` — HIGH 0, MEDIUM 1, LOW 2
- 메인이 코드를 직접 열어 확인한 뒤 합친 최종 판정이다.

## 최종 판정
| # | 등급 | 내용 | 출처 | 직접 확인 | 조치 |
|---|---|---|---|---|---|
| 1 | P1 | 관리자 사건 저장 JSON에서 tier/source가 빠지면 검증은 MAJOR/STORY로 보고 DATA 규칙을 건너뛰지만 저장은 DB의 기존 DATA 값을 유지 → 검증 우회 | A | 예 (`EventDefinitionValidator` 229-230행, `EventDefinitionRepository.update` 182-183행) | **수정함** (`3aecb26`): 빠진 값을 기존 정의로 채운 뒤 검증·저장, 이중 조회 제거, 거절 테스트 추가 |
| 2 | P1 | "목표 없음(개편 전 기록)" 표시 경로 테스트 없음 | A | 예 | **수정함**: 랭킹 API·엔딩 요약·공유 HTML 백엔드 테스트, 목 데이터에 개편 전 기록 추가 후 랭킹·엔딩 화면 테스트 |
| 3 | P1 | STORY 사건 문구의 `{area.*}` DATA 토큰을 막지 않음(출처 표시 없이 실제 값처럼 보임) | B (MEDIUM) | 예 (`turningPoint()`의 STORY 분기) | **수정함**: STORY도 `quarterLabel` 포함 모든 `{area.*}` 거절, 기존 STORY 시드 전수 통과 테스트 |
| - | P2 | 새 검증 규칙이 분기 로드에도 적용되므로 공개 서버의 관리자 편집 정의가 규칙을 어기면 배포 직후 빠짐 | A | 공개 서버 읽기 전용 조회로 확인: DATA 9개 모두 MINOR, STORY 문구·반응·순간 문구에 `{area.` 없음, 기록 0건 | 영향 없음 |
| - | P2 | `not`/`any` 안의 DATA 토큰 허용, 선택 시 목표 달성 배너 없음, V14_3 시간대 의존·`rev` 미증가, 화면별 null 표시 차이, 목 모드 2호점 미구현 등 | A | - | 기록 |
| - | LOW | `EventDefinitionRepository.update`를 관리자 서비스 밖에서 tier/source 없이 부르면 NPE 가능, `"tier": null` 명시 입력은 400 | B 재확인 | 예 (현재 호출자는 관리자 서비스뿐) | 기록 |

P0는 두 리뷰 모두 0건. Flyway는 새 파일 `V14_3__review2_fixes.sql`만 추가, 골든 파일 diff 0, 새 난수 소비 없음.

## 검증 (메인이 직접 실행)
- 백엔드 `gradlew clean check`: 43개 스위트, 256개 통과(실패·오류·건너뜀 0).
- 프론트 `npm test -- --run`: 12개 파일, 94개 통과. `lint`, `build` 통과.
- 밸런스 재측정(구현자 실행, 22,000게임): 생존율 59.91%(기준 59.93%), 선택 없는 분기 8.33%(동일), 목표 달성률 61.00/36.64/24.70/50.46/8.64%. 3%p 이상 변동 없음.
- 2단계 재확인(Gemini): 수정 3건 모두 해결됨.
