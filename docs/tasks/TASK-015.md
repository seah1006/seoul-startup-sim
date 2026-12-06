# TASK-015: 실서비스 기반 1단계 (약관·카카오 로그인·운영 감시·정리 배치·배포 자동화·보안)

- 사용자 승인(2026-12-06): 실서비스 수준 1단계 S1~S6 진행. 계정 복구는 **카카오 로그인 추가**로. 도메인·외부 가동 감시는 보류.
- 사용자가 정하지 않은 값은 문서·보고에 **임의 지정**으로 표시.
- 작업 분할(서로 다른 worktree, 파일 겹침 최소화)
  - **TASK-015-auth (S1 + S2)**: `task/TASK-015-auth`, `C:\Users\my\dev\sss-015a`
  - **TASK-015-ops (S3 + S4 + S6)**: `task/TASK-015-ops`, `C:\Users\my\dev\sss-015o`
  - **TASK-015-deploy (S5)**: `task/TASK-015-deploy`, `C:\Users\my\dev\sss-015d`
- 공통 규칙
  - 배포된 Flyway V1~V17 수정 금지. 새 마이그레이션은 **auth만** `V18__kakao_login_consent.sql`. ops·deploy는 마이그레이션 금지.
  - 골든 테스트 리소스(`backend/src/test/resources`) 변경 금지. 게임 결과 불변. 새 난수 스트림 금지.
  - push·배포·공개 서버 접속 금지. 메인 저장소 폴더 수정 금지. 메인 DB(localhost:5433) 쓰기 금지(테스트는 Testcontainers). 비밀값 커밋·로그 출력 금지.
  - Gradle은 `.\gradlew.bat --no-daemon ...`로만. **`--stop` 금지**(다른 worktree 빌드를 끊음).
  - API 계약 `docs/api/API_CONTRACT.md`(현재 v1.6)는 **auth만** v1.7로 올려 수정. ops가 공개 API를 바꾸면 계약 파일을 건드리지 말고 바꿀 문장을 보고.
  - `docs/DEPLOY.md`는 **deploy만** 수정. ops는 새 문서 `docs/OPERATIONS.md`에 쓴다.
  - 새 라이브러리 추가는 Spring Boot 스타터(예: actuator)·이미 쓰는 것의 범위 안에서만. 그 밖은 추가하지 말고 보고.
  - 리뷰 기준 `docs/REVIEW_GUIDE.md`를 미리 지킨다.

## S1. 개인정보처리방침·이용약관 (auth)
- 프론트 공개 페이지 `/privacy`, `/terms` + 모든 화면 하단(푸터)에 링크. 문구는 존댓말, 짧은 절 구성.
- **내용은 실제 코드에서 확인한 사실만**: 수집 항목(아이디, 비밀번호는 BCrypt 해시로만, 닉네임, 카카오 회원번호(카카오 로그인 시, 프로필·이메일은 받지 않음), 게임 기록, 게시글·댓글, 접속 시 IP(요청 제한 용도로 메모리에서만 쓰는지, 로그에 남는지 코드·Caddy 설정으로 확인해 사실대로)), 이용 목적, 보관 기간과 탈퇴 시 처리(현재 `AuthService.delete`가 무엇을 지우고 무엇을 남기는지 코드대로: 예 soft delete, 게시글 처리), 제3자 제공 없음, 처리 위탁(서버: Oracle Cloud 춘천 리전, 로그인: 카카오), 쿠키·로컬 저장소 사용(토큰 보관 방식 코드대로), 이용자 권리, 시행일.
- 개인정보 보호책임자 이름·연락처는 **사용자 입력이 필요**하다. 설정값(`app.legal.contact-name`, `app.legal.contact-email` 등 환경 변수, 비어 있으면 "운영자 연락처 준비 중" 표시)으로 빼고 코드에 하드코딩하지 마라. 프론트에서 쓰려면 공개 설정 API(`GET /api/public-config`) 또는 빌드 변수 중 단순한 쪽.
- 약관: 서비스 성격(가상 게임, 서울시 공공데이터 기반, **실제 창업·투자 조언이 아님**), 데이터 출처, 게시물 책임과 운영자의 숨김·삭제 권한, 계정 정지, 면책, 변경 고지.
- 동의: 회원가입(아이디/비밀번호)과 카카오 최초 가입 모두 **필수 동의 체크**(약관·개인정보 각각 또는 통합 1개, 근거 보고). 서버가 동의 없이 가입을 거절(400). `users.terms_agreed_at timestamptz`, `users.terms_version text` 저장(V18). 기존 회원은 NULL 허용(다음 로그인 때 재동의 요구는 이번 범위 밖, 보고에 남김). 약관 버전 문자열은 임의 지정(예 `2026-12-06`).
- 페이지 상단에 "이 문서는 운영 참고용 초안이며 법률 자문을 거치지 않았습니다"를 **화면에는 넣지 말고** 저장소 문서(`docs/legal/README.md`)에만 적는다.

## S2. 카카오 로그인 (auth)
### 흐름 (서버 측 인가 코드 방식, 클라이언트 시크릿은 선택)
1. 프론트 "카카오로 계속하기" → `POST /api/auth/kakao/authorize` (`{ mode: "login" | "link" }`, 게스트·회원 토큰 있으면 헤더) → `{ url }`. 서버는 `state`(랜덤, 10분 만료, 임의 지정)를 저장하고 mode·요청한 사용자 id·PKCE 없이도 되지만 가능하면 state 1회용으로.
2. 브라우저가 카카오 인가 페이지로 → 카카오가 프론트 `/auth/kakao/callback?code&state`로 돌려보냄.
3. 프론트가 `POST /api/auth/kakao/callback` (`{ code, state, agreeTerms? }`, 현재 토큰 헤더) → 서버가 `https://kauth.kakao.com/oauth/token`으로 코드 교환(REST API 키, Redirect URI, 시크릿이 설정돼 있으면 포함) → `https://kapi.kakao.com/v2/user/me`로 회원번호만 조회 → 카카오 액세스 토큰은 **저장하지 않음**.
4. 처리 규칙
   - 이 카카오 회원번호를 가진 활성 사용자 있음 → 그 회원으로 로그인(토큰 발급). 요청에 게스트 토큰이 있으면 기존 로그인 규칙과 같게 처리(게스트 게임을 회원에게 넘기는 규칙이 이미 있으면 따르고, 없으면 넘기지 않음 — 근거 보고).
   - 없음 + mode=login → **신규 가입**: 동의(`agreeTerms=true`)가 없으면 `409 TERMS_REQUIRED`로 돌려주고 프론트가 동의 화면을 보여 준 뒤 같은 state로 재시도(state·코드 재사용이 불가하면 서버가 교환 결과를 짧게(5분, 임의 지정) 보관하는 1회용 가입 토큰을 발급). 요청에 게스트 토큰이 있으면 **그 게스트를 회원으로 전환**(users.id 유지, 기존 ID/비밀번호 가입의 게스트 전환과 같은 의미), 없으면 새 사용자. 닉네임은 게스트면 유지, 새 사용자면 기존 게스트 닉네임 규칙으로 생성(나중에 변경 가능).
   - mode=link(로그인한 회원) → 그 회원에 kakao_id 연결. 이미 다른 회원이 쓰는 카카오면 `409 KAKAO_ALREADY_LINKED`.
   - 연결 해제 `DELETE /api/auth/me/kakao`: 비밀번호가 있는 회원만(카카오로만 가입한 회원이 해제하면 로그인 수단이 없어짐 → 400).
5. DB(V18): `users_member_credentials` CHECK를 "MEMBER면 (login_id·password_hash) 또는 kakao_id 중 하나는 있어야 함"으로 완화. `users.kakao_id`는 기존 유니크 유지(탈퇴 시 NULL로 비워 재가입 가능하게 — 기존 탈퇴 로직에 추가). 동의 컬럼 2개.
6. 카카오만 쓰는 회원의 비밀번호 변경·탈퇴: 탈퇴는 비밀번호 대신 확인 문구(예: 닉네임 입력) 또는 최근 로그인 시간 기준 중 단순한 쪽, 근거 보고. 비밀번호 설정(카카오 회원이 ID/비밀번호 추가)은 이번 범위 밖이면 보고.
7. 설정: `KAKAO_REST_API_KEY`(필수, 없으면 카카오 버튼 숨김 + API 503 `KAKAO_DISABLED`), `KAKAO_CLIENT_SECRET`(선택), `KAKAO_REDIRECT_URI`(예 `https://<주소>/auth/kakao/callback`). 기존 `SecretMasker`가 카카오 값을 이미 가리는지 확인.
8. 보안: state 1회용·만료·mode/사용자 바인딩, 로그에 code·토큰 출력 금지, 카카오 HTTP 호출 타임아웃(5초, 임의 지정), 실패는 502 `KAKAO_UNAVAILABLE`. 로그인 시도 제한은 기존 IP 제한 필터에 포함되는지 확인.
9. 프론트: 로그인·가입 화면에 카카오 버튼(카카오 디자인 가이드의 노란 버튼 문구 "카카오 로그인" 계열), `/auth/kakao/callback` 처리 화면, 동의 단계, 내 정보에서 연결·해제 표시. 목(mock) 모드에서도 흐름이 돌게(가짜 콜백).
10. 테스트: 카카오 HTTP는 테스트용 가짜 서버나 대체 빈으로(실제 카카오 호출 금지). 신규 가입(동의 필요 409 → 동의 후 성공), 게스트 전환(users.id 유지, 게임 소유 유지), 기존 회원 로그인, 연결·중복 409, 해제 규칙, state 재사용·만료·위조 거절, 키 없으면 503, 탈퇴 후 같은 카카오로 재가입, V18 업그레이드(기존 회원 CHECK 통과). 프론트 화면 테스트.
- 사용자 입력이 필요한 것(구현자는 하지 않음, 메인이 처리): 카카오 개발자 콘솔에서 로그인 활성화·Redirect URI 등록·REST 키를 서버 `.env`에 넣기.

## S3. 운영 감시 (ops)
- 구조화 로그: 운영 프로필에서 JSON 한 줄 로그(Spring Boot 기본 structured logging 기능이 있으면 그것, `logging.structured.format.console`), 요청 ID(헤더 `X-Request-Id`가 없으면 생성, 응답에도 넣고 MDC에), 비밀값·토큰·비밀번호·카카오 code가 로그에 안 나오게(기존 `SecretMasker` 활용).
- Actuator: `/actuator/health`(DB 포함), 필요한 최소 지표만. 외부에 노출하지 말고(Caddy에서 막거나 관리 포트 분리) 서버 안에서만 확인. 기존 `/api/health/db`는 유지.
- 관리자 화면 "최근 오류": 최근 서버 오류(500대) 200건(임의 지정)을 메모리 링 버퍼로 보관해 시각·경로·요청 ID·예외 종류·메시지(마스킹)를 보여 줌. DB 테이블 금지.
- 서버 자체 점검: 외부 감시는 보류이므로, 서버 cron으로 5분마다 `/api/health/db`를 확인해 실패를 로그 파일에 남기고 컨테이너가 unhealthy면 재시작하는 스크립트(`deploy/healthcheck.sh` + cron 설치 스크립트). docker compose healthcheck가 이미 있으면 그 위에서 단순하게.
- `docs/OPERATIONS.md`: 로그 보는 법, 최근 오류 화면, 점검 스크립트.

## S4. 정리 배치 (ops)
- 매일 03:30 KST(임의 지정) 스케줄러: 만료되었거나 폐기된 지 7일 지난 `auth_sessions` 삭제, 생성 7일 지난 `idempotency_keys` 삭제(진행 중 게임의 재시도 보호에 필요한 기간이 7일보다 짧은지 코드로 확인해 근거 보고), auth의 카카오 state 테이블을 쓰게 되면 그쪽은 auth가 처리. 배치마다 삭제 건수 로그.
- 여러 인스턴스 대비 advisory lock, 큰 삭제는 묶음(예 5,000건씩) 처리.
- 게임·기록·게시판 데이터는 절대 삭제하지 않는다. 테스트로 대상만 지워지는지 확인.

## S6. 보안 마무리 (ops)
- Caddy 보안 헤더: `Strict-Transport-Security`(max-age 1년, 임의 지정), `Content-Security-Policy`(카카오 지도 SDK `dapi.kakao.com`, 지도 타일·이미지 도메인, 카카오 로그인은 페이지 이동이라 CSP 영향 없음 — 실제 프론트가 불러오는 외부 리소스를 코드로 전수 확인해 허용 목록 작성, 처음엔 `Content-Security-Policy-Report-Only`로 넣을지 근거와 함께 결정), `Permissions-Policy`. Thymeleaf 공유·관리자 페이지도 깨지지 않게.
- `.github/dependabot.yml`: gradle(backend), npm(frontend), github-actions, 주 1회, PR 개수 제한.
- 관리자 로그인 시도 제한이 있는지 확인하고 없으면 기존 IP 제한 방식으로 추가.
- 로컬에서 Caddyfile 문법 검사 방법이 없으면 구조 검토로 대신하고 보고.

## S5. 배포 자동화와 롤백 (deploy)
- 결정(메인, 임의 지정): 서버 SSH 키를 GitHub에 맡기지 않기 위해 **배포는 계속 집 PC 스크립트**로 하되 안전장치를 넣는다.
- `deploy_server.ps1` 강화
  1. 사전 검사: 작업 트리 깨끗함, 현재 커밋이 `origin/main`과 같음, 그 커밋의 GitHub Actions CI가 성공(공개 API `GET /repos/seah1006/seoul-startup-sim/actions/runs?head_sha=`로 확인, 토큰 불필요), 실패·진행 중이면 중단(`-Force`로 우회 가능하되 경고).
  2. 배포 전 서버 DB 백업(`backup_server.sh`를 이번 배포용 이름으로 실행, 날짜 백업과 별개로 최근 3개만 보관, 임의 지정).
  3. 서버에 릴리스 보관: `~/sss/releases/<커밋>/`에 app.jar·frontend/dist 보관(최근 3개, 임의 지정), `current` 전환은 compose가 읽는 경로를 바꾸는 방식 등 단순한 쪽.
  4. 배포 후 확인: `/api/health/db` 200, 홈 200, 앱 로그에 기동 완료, 실패하면 **이전 릴리스로 자동 롤백** 후 실패 종료. DB 마이그레이션이 이미 적용된 경우 롤백은 앱만 되돌리고 DB는 그대로임을 경고로 출력(Flyway는 되돌리지 않음).
  5. 끝에 읽기 전용 E2E 스모크(`npm run e2e:smoke`, BASE_URL=공개 주소) 선택 실행(`-Smoke`).
- `deploy/rollback_server.ps1`: 지정 커밋(또는 직전) 릴리스로 되돌리기.
- `docs/DEPLOY.md`에 새 절차, 롤백, 주의(DB는 되돌아가지 않음).
- 검증: 서버 접속 금지이므로, 원격 명령 부분은 **로컬 Docker로 흉내 낸 서버**(예: 임시 컨테이너에 sshd 대신, 스크립트를 "원격 실행 함수"로 분리해 로컬 셸에서 같은 명령을 돌리는 드라이런 모드 `-DryRun`)로 확인. 실제 서버 실행은 메인이 한다.

## 완료 조건 (각 작업)
- `cd backend; .\gradlew.bat --no-daemon clean check` 통과(현재 278개 + 추가), 골든 diff 0. (deploy가 백엔드를 안 건드리면 생략)
- `cd frontend; npm test -- --run`, `npm run lint`, `npm run build` 통과(현재 120개 + 추가). 프론트 명령 전 `$env:npm_config_script_shell=(Get-Command pwsh).Source`.
- 보고: 커밋, 바꾼 파일, 결정과 근거, 임의 지정 값, 테스트 개수, 사용자 입력이 필요한 항목, 남은 위험.
