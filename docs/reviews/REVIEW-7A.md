# REVIEW-7A: TASK-015 1단계 규칙 리뷰 (auth · ops · deploy)

- 범위: `git diff 3e98143..HEAD`
  - auth `task/TASK-015-auth` 49a5e18 (S1 약관·처리방침·동의, S2 카카오 로그인, V18)
  - ops `task/TASK-015-ops` 2d4e8dd, 530991a (S3 로그·요청 ID·actuator·최근 오류, S4 정리 배치, S6 보안 헤더·Dependabot·관리자 로그인 제한, healthcheck)
  - deploy `task/TASK-015-deploy` fd55a9e (S5 CI 게이트·배포 전 백업·릴리스 보관·자동 롤백)
- 기준: `docs/REVIEW_GUIDE.md`, `docs/tasks/TASK-015.md`, `docs/api/API_CONTRACT.md`, `docs/DESIGN.md`
- 방식: 읽기 전용 코드 검토. 테스트는 메인 실행 결과(auth 백엔드 284, ops 282, 프론트 auth 123, ops 120 통과)를 그대로 신뢰했고 다시 돌리지 않았다. 병합 충돌은 `git merge-tree --write-tree`로만 확인했다(워크트리·ref는 바꾸지 않음).

## 결론

**P0 0개, P1 5개, P2 15개.** 세 브랜치 모두 P0 없이 병합할 수 있다. 다만 P1-1(load_data.ps1을 실행하면 운영이 레거시 앱으로 돌아가는 문제)은 deploy를 병합해 첫 관리형 배포를 하기 전에 막는 것을 권한다. P1-2(카카오 `/v2/user/me` 호출 형식)는 실제 키를 넣은 뒤 손으로 한 번 확인해야 한다.

- 카카오 OAuth의 핵심 보안 요건은 충족한다. state는 UUID 1회용이고 10분 뒤 만료되며, 요청자 userId와 세션 토큰 해시에 묶여 있다. 프론트는 sessionStorage의 state와 일치할 때만 콜백을 호출하므로 로그인 CSRF와 남의 카카오 강제 연결을 막는다. 코드를 재사용할 수 없고, 동의 재시도도 같은 사용자·세션·코드 해시로만 할 수 있다. 토큰·코드는 저장하지 않고 로그에도 남기지 않는다. 타임아웃은 5초이고 키가 없으면 503이다. 게스트 전환은 요청자 본인 게스트 행을 promote하므로 `users.id`가 유지되고, 다른 사람의 게임을 가져오지 않는다.
- V18의 CHECK 완화는 기존 회원·게스트·탈퇴 행에서 모두 참이다. 탈퇴 시 `kakao_id`도 해제된다. Flyway 기본값(`*:future` 무시) 덕분에 이전 앱으로 롤백해도 기동은 된다. 다만 P2-7의 데이터 꼬리가 남는다.
- 정리 배치는 `auth_sessions`와 `idempotency_keys`만 지운다. 멱등 키는 `status <> 'PLAYING'`(현재 상태값은 PLAYING/ENDED뿐)으로 제한해 진행 중 게임의 키를 보존한다. advisory lock은 별도 연결의 트랜잭션 잠금으로 잡는다. 게임·기록·게시판 데이터를 지울 경로는 없다.
- 병합 충돌은 auth+ops의 `SecretMasker.java` 1곳뿐이다(P2-1). deploy와는 충돌이 없다. `docker-compose.serve.yml`, `Caddyfile`, `application-serve.yml`, docs는 자동 병합된다.

## P1

### [P1-1] deploy `deploy/load_data.ps1:15-21`, `docs/DEPLOY.md:43-44` — 관리형 릴리스 전환 뒤 load_data.ps1이 레거시 루트 파일로 app/caddy를 재생성
- 근거: `release_server.sh`는 첫 전환 뒤 `~/sss/releases/<SHA>`를 `--project-directory`로 쓰고, 루트의 jar·dist·compose·Caddyfile은 "레거시"로 그대로 둔다. 그런데 `load_data.ps1`은 여전히 `cd ~/sss; docker compose -p sss -f docker-compose.serve.yml stop app caddy … up -d --wait`로 루트 compose를 쓴다. 바인드 마운트 경로가 달라 compose가 app과 caddy를 다시 만든다. 그 결과 (1) 옛 app.jar가 V18 이후 DB에서 돌고, (2) 옛 Caddyfile이라 보안 헤더와 actuator 차단이 빠지며, (3) 루트 compose에 KAKAO_* 환경 변수가 없어 카카오가 꺼지고, (4) `current` 기록과 실제 실행 중인 컨테이너가 어긋난다. `DEPLOY.md:43-44` "분기 데이터 갱신"은 아직 load_data.ps1 실행을 안내한다. StageOnly 쪽에만 "live에서 load_data 금지" 가드가 있다(`release_server.sh:143`).
- 제안: load_data.ps1의 원격 명령 맨 앞에 `[[ ! -e ~/sss/current ]] || { echo '관리형 릴리스 서버에서는 사용 금지'; exit 1; }` 가드를 넣는다. 또는 `current` 첫 줄의 릴리스 디렉터리로 `--project-directory`/`-f`를 바꾼다. DEPLOY.md "분기 데이터 갱신"에도 같은 경고를 적는다.

### [P1-2] auth `backend/.../auth/KakaoClient.java:53` — `/v2/user/me`를 POST `property_keys=[]`로 호출 (확인 필요)
- 근거: 테스트는 가짜 서버로만 확인했다. 카카오 사용자 정보 API에 빈 배열 `property_keys=[]`를 보냈을 때 200과 `id`를 주는지는 저장소 안에서 확인할 근거가 없다. 거절되면 모든 카카오 로그인이 502 `KAKAO_UNAVAILABLE`로 실패한다. `id`는 기본으로 항상 내려오므로 이 파라미터가 필요 없다.
- 제안: 파라미터 없이 `GET https://kapi.kakao.com/v2/user/me`(Authorization 헤더만)로 바꾼다. 또는 실제 키 설정 뒤 메인이 스테이징에서 한 번 수동 확인한다.

### [P1-3] auth `backend/.../auth/AuthService.java:155,162` — 로그인된 회원이 mode=login으로 미등록 카카오를 쓰면 동의 화면 뒤에 `409 ALREADY_MEMBER`, 계약에 없는 코드
- 근거: `if (!agreed) throw TERMS_REQUIRED`(155)가 요청자 역할 검사(162)보다 먼저 실행된다. 회원 토큰을 가진 사용자는 동의 화면을 거쳐 동의한 뒤에야 `ALREADY_MEMBER`를 받는다. `API_CONTRACT.md` 10장에는 `ALREADY_MEMBER`가 없다(REVIEW_GUIDE P1의 계약 불일치).
- 제안: 회원 요청자 검사를 동의 검사 앞으로 옮긴다. 계약 10장 `login` 항목에 "회원 토큰으로 미등록 카카오 → 409 `ALREADY_MEMBER`(연결은 link 사용)"를 추가한다. 프론트에서 회원에게는 로그인 화면의 카카오 버튼을 숨기는 것도 고려한다.

### [P1-4] ops `deploy/Caddyfile:5` — CSP 허용 목록에 카카오 지도 SDK의 하위 리소스 호스트가 없음 (확인 필요)
- 근거: `AreaMap.tsx`는 `dapi.kakao.com/v2/maps/sdk.js`만 직접 넣는다. 그러나 SDK는 실행 중에 `t1.daumcdn.net`의 본체 스크립트와 `map*.daumcdn.net`·`mts.daumcdn.net` 등의 타일 이미지를 불러오는 것으로 알려져 있다. 지금 허용 목록에는 `*.kakaocdn.net`만 있다. 현재는 Report-Only라 화면은 깨지지 않는다. 하지만 지시서 S6은 외부 리소스를 전수 확인해 목록을 만들라고 했다. `report-uri`가 없어 위반은 브라우저 콘솔에서 사람이 직접 봐야만 드러난다. 이 상태로 강제 모드로 바꾸면 지도가 깨진다.
- 제안: 배포 후 지도 화면의 콘솔과 Network에서 실제 호스트를 확인해 `script-src`·`img-src`에 `https://*.daumcdn.net`을 추가한다(OPERATIONS.md에 이미 확인 절차가 있음). 강제 전환은 그 확인 뒤에 한다.

### [P1-5] ops `common/ApiExceptionHandler.java:64`, `common/SecretMasker.java:22-25` — 5xx 스택과 메시지가 어디에도 남지 않음
- 근거: 기존에는 마스킹한 스택을 ERROR 로그로 남겼는데 이를 제거했다. 새 `RequestObservabilityFilter`는 예외 클래스 단순명과 "**** (예외 메시지 숨김)"만 기록한다. 운영 중 500이 나면 원인 위치(클래스·줄)를 알아낼 방법이 없다. 운영 감시라는 S3의 목적에서 보면 이전보다 후퇴했다. 지시서는 "메시지(마스킹)"를 요구했는데 실제로는 메시지 전체를 숨긴다.
- 제안: 관리자 화면은 지금처럼 숨긴 메시지를 유지한다. 서버 JSON 로그에는 `masker.mask()`를 거친 스택 상위 몇 프레임을 `stackTrace` 키 등으로 남긴다. 또는 스택 프레임(클래스·메서드·줄)만 남기고 메시지는 계속 숨긴다.

## P2

- **[P2-1] auth+ops `common/SecretMasker.java:20,34`(auth) / `:22-41`(ops) — 병합 충돌.** 두 브랜치가 같은 `KAKAO_REST_API_KEY` 필드를 다른 이름(`kakaoRestKey`, `kakaoRestApiKey`)으로 추가했고 배열 줄도 함께 고쳐 충돌한다. 해결할 때 한 필드만 남긴다. ops의 `diagnosticMessage`와 확장 정규식도 유지해야 한다. `IpRateLimitFilter`는 자동 병합되며 결과에 kakao 경로와 `/admin/login`이 모두 들어간다.
- **[P2-2] auth `auth/KakaoLogin.java:18,73` — 전역 state 상한 4,096.** 익명 authorize로 상한을 채우면 10분 동안 모두에게 503이 난다. IP당 20회 제한이 있어 약 205개 IP가 필요하므로 위험은 낮다. IP당 대기 state 수 상한(예: 5개)을 두는 방법을 제안한다.
- **[P2-3] auth `auth/AuthService.java:292` — 카카오 전용 회원은 닉네임 입력만으로 탈퇴된다.** localStorage 토큰이 탈취되면 바로 탈퇴시킬 수 있다(비밀번호 회원은 비밀번호가 필요함). 지시서가 허용한 방식이지만, 장기적으로는 탈퇴 직전 카카오 재인증을 받는 방식을 권한다.
- **[P2-4] auth `auth/AuthRepository.java:38` — `findByKakaoForUpdate`에 `role = 'MEMBER'` 조건이 없다.** 지금은 kakao_id를 쓰는 다른 경로가 없어 안전하다. 그래도 GUEST 행에 kakao_id가 생기면 MEMBER 토큰이 발급되므로 방어적으로 역할 조건을 추가하는 것을 권한다.
- **[P2-5] auth/ops `IpRateLimitFilter` — 카카오 한 번의 흐름이 2~3회(authorize, callback, 동의 재시도)를 쓰고 guest·signup·login과 IP당 20회를 함께 쓴다.** 학교 NAT처럼 IP를 공유하는 환경에서는 429가 쉽게 날 수 있다. 운영 관찰 뒤 조정한다.
- **[P2-6] auth 프론트 `components/Kakao.tsx` — authorize와 callback 사이에 다른 탭에서 게스트 토큰이 생기면 INVALID_KAKAO_STATE가 난다.** 안전한 쪽으로 실패하므로 기록만 남긴다.
- **[P2-7] auth V18 롤백 호환.** 롤백 창 동안 이전 앱에서 탈퇴한 비밀번호+카카오 회원은 `kakao_id`가 남는다. 재배포 후에는 같은 카카오로 재가입할 때 유니크 충돌로 `KAKAO_ALREADY_LINKED`가 영구히 난다. 이전 앱으로 가입한 회원은 동의 기록이 NULL이다. 롤백 뒤 재배포할 때 `UPDATE users SET kakao_id = NULL WHERE deleted_at IS NOT NULL`을 점검하라고 DEPLOY.md에 적어 두는 정도면 된다.
- **[P2-8] auth `frontend/.../Legal.tsx:69` — 탈퇴 후 비밀번호 해시와 login_id를 무기한 보관한다(문장 자체는 코드와 일치).** 개인정보보호법상 목적 달성 후 파기 의무와 충돌할 소지가 있다(법적 확인 필요). V18 CHECK에 `deleted_at IS NOT NULL` 예외가 생겼으므로 탈퇴 시 `password_hash = NULL`로 지울 수 있다. 다만 이것은 범위 밖 변경이라 사용자 승인이 필요하다.
- **[P2-9] auth `Legal.tsx:63,75` — 처리방침에서 빠진 내용.** (1) 지도 화면은 카카오 지도 SDK를, 화면 글꼴은 Google Fonts를 브라우저에서 직접 불러오므로 이용자 IP가 카카오·구글에 전달된다. (2) 게스트(비회원)의 자동 닉네임과 게임 기록, 게스트 토큰. (3) 만 14세 미만 가입. 사실과 다른 문장은 아니고 누락이라 P2로 둔다. "요청별 접속 로그 미활성" 문장은 ops 병합 후에도 사실이다. 실패 요청 로그에 IP가 없고 Caddy access log도 없다. 다만 Caddy의 TLS 오류 로그에는 원격 IP가 찍힐 수 있다(README에 인프라 로그 확인으로 이미 적혀 있음).
- **[P2-10] ops `common/RequestObservabilityFilter.java:46` — 카카오 502/503(AuthException)도 "서버 오류"로 ERROR 로그와 최근 오류에 쌓인다.** 키 미설정 상태에서 누군가 호출하면 잡음이 생긴다. `AuthException`처럼 의도된 응답은 제외하거나 WARN으로 낮추는 것을 권한다.
- **[P2-11] ops `RequestObservabilityFilter.java:39` — 클라이언트가 보낸 `X-Request-Id`를 그대로 쓴다.** 형식 검사가 있어 로그 주입은 막는다. 하지만 다른 요청 ID를 사칭하거나 충돌시킬 수 있다. Caddy에서 `header_up -X-Request-Id`로 지우거나 서버에서 늘 새로 생성하는 방법을 고려한다.
- **[P2-12] ops `deploy/Caddyfile:4` — HSTS 1년.** sslip.io 단일 호스트이고 `includeSubDomains`·preload가 없어 영향은 작다. 다만 되돌리기 어렵다. 처음에는 짧은 max-age(예: 1일)로 시작하는 방법도 있다(임의 지정 값의 대안).
- **[P2-13] ops/deploy `deploy/healthcheck.sh:36` ↔ `deploy/release_server.sh:59` — 공유 잠금이 없다.** 배포·자동 롤백 도중 cron 점검이 `docker restart`를 할 수 있다. start_period(90초) 동안은 unhealthy가 되지 않아 가능성은 낮다. healthcheck가 `~/sss/.release.lock`을 `flock -n`으로 확인한 뒤 건너뛰게 하면 깔끔하다. healthcheck.sh는 배포 묶음에 없고 수동 scp 대상이다(OPERATIONS.md에 적혀 있음).
- **[P2-14] deploy `deploy/release_server.sh:59` — 확인용 probe가 서버 안에서 자기 공개 주소(sslip.io)로 HTTPS를 요청한다.** OCI의 헤어핀 라우팅과 iptables 설정에 따라 실패할 수 있다(확인 필요). 실패하면 정상 배포도 자동 롤백된다. 첫 실제 배포 전에 서버에서 `curl https://<주소>/api/health/db`를 수동으로 확인한다.
- **[P2-15] deploy `deploy_server.ps1` `-Force`가 CI 실패뿐 아니라 더러운 작업 트리와 origin/main 불일치까지 한꺼번에 우회한다.** 문서에 적혀 있지만, 커밋 SHA로 이름 붙인 릴리스가 실제 내용과 달라질 수 있다. 작업 트리 검사는 `-Force`로 우회하지 못하게 분리하는 것을 권한다.

## 확인한 항목(문제 없음)

- state: `UUID`(36자) 1회용(`take`에서 제거), TTL 10분. `userId`와 `tokenHash` 모두 일치해야 하고, 동의 재보관은 5분에 코드 해시까지 묶는다. 외부 HTTP 호출 동안 저장소 잠금을 잡지 않는다.
- 로그인 CSRF: 익명 state는 서버만으로는 누구나 완료할 수 있지만, 프론트가 같은 탭 sessionStorage의 state와 맞을 때만 콜백을 보낸다. 콜백 URL의 code와 state는 `replaceState`로 지운다. Referrer-Policy는 strict-origin-when-cross-origin이다.
- link 모드는 회원 토큰에 바인딩된다. 다른 회원의 카카오면 유니크 충돌로 `KAKAO_ALREADY_LINKED`가 난다. 같은 카카오면 멱등하게 성공한다. 해제는 비밀번호가 있는 회원만 할 수 있다.
- 게스트 전환: 요청자 게스트 행을 `FOR UPDATE`로 잠그고 role, is_guest, kakao_id, 동의를 갱신한다. id는 그대로이고 게스트 세션은 폐기한다. 동시 가입은 유니크 제약으로 409가 나고 트랜잭션이 롤백된다.
- KakaoClient: 원래 예외와 본문을 밖으로 전달하지 않는다. 리다이렉트를 따라가지 않는다(HttpClient 기본값). 연결과 요청 각각 5초 제한. `SecretMasker`가 REST 키·시크릿과 `code`·`state`·`token` 쿼리를 가린다(ops).
- V18: `DROP` 후 `ADD CHECK`를 한 ALTER로 처리한다. 기존 데이터는 이전 조건보다 넓은 새 조건을 항상 만족한다. 과거 코드에서 kakao_id를 쓴 곳이 없어 레거시 값도 없다.
- 약관·처리방침 문장: 수집 항목(아이디, BCrypt, 닉네임, 카카오 회원번호만), 동의 시각과 버전, 메모리에서 IP 사용, 탈퇴 처리(닉네임 변경, kakao_id NULL, 세션 폐기, 나머지 보존), localStorage와 sessionStorage 설명이 모두 코드와 일치한다.
- actuator: 관리 포트 127.0.0.1:8081은 컨테이너 안에서만 열리고 publish하지 않는다. Caddy도 `/actuator*`에 404를 준다. health만 열고 세부 정보는 never.
- 최근 오류: 경로는 매핑 패턴이라 ID나 쿼리가 없다. 메시지는 숨긴다. 메모리 200건이며 관리자 영역(`/admin/**`) 안에 있다.
- CSP: Thymeleaf 공유·관리자 템플릿에 인라인 `<script>`·이벤트 속성이 없다. 공유 페이지의 인라인 `<style>`과 Google Fonts는 허용된다. Vite 빌드도 인라인 스크립트가 없다.
- 정리 배치: serve 프로필에서만 cron을 켠다. 5,000건씩 나눠 지우고 `SKIP LOCKED`를 쓴다. `auth_sessions`를 참조하는 FK는 없다. ENDED 게임의 7일 지난 키를 지운 뒤 같은 요청이 다시 오면 캐시 응답 대신 상태 오류가 나지만, 게임 판정에는 영향이 없다.
- 배포: `.env`는 읽기만 하고 묶음에 넣지 않는다. db는 `--no-deps`로 건드리지 않고, compose 프로젝트 `sss`와 이름 있는 볼륨을 그대로 쓴다. 백업이 실패하면 서비스를 바꾸기 전에 중단한다. 첫 전환 때 기존 사이트가 200인지 확인하고 legacy 사본을 남긴다. 자동·수동 롤백 모두 DB는 되돌리지 않는다는 경고를 출력한다. CI 게이트는 main push 실행의 `completed/success`만 인정한다. 기동 로그 grep은 JSON 로그(ops 병합 후)에서도 message 문자열에 걸린다.
- 병합: auth+deploy와 ops+deploy는 충돌이 없다. auth+ops는 `SecretMasker.java` 1곳만 충돌한다.
