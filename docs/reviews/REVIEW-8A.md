# REVIEW-8A: TASK-015 통합 브랜치 1단계 규칙 리뷰

- 범위: `git diff main...integrate/TASK-015` (main=84342c8 = merge-base, HEAD 07ed0a6). 58개 파일, +3448/−170.
  - 이번 통합에서 새로 들어온 부분: auth `daa85f9`(카카오 탈퇴 재인증 OIDC ID 토큰 검증), deploy `21a95cd`(대상 서버 루프백 확인·`release-id.txt`·롤백 카카오 호환 가드), ops 병합 `e97cc97`의 `SecretMasker` 충돌 해결, main `3e2d89f`의 Caddyfile 호가 블록 보존.
- 기준: `docs/REVIEW_GUIDE.md`, `docs/tasks/TASK-015.md`, `docs/api/API_CONTRACT.md` v1.7, `docs/reviews/REVIEW-7A.md`, `REVIEW-7B.md`
- 방식: 읽기 전용 정적 검토. 빌드·테스트·배포는 실행하지 않았다(다른 빌드 진행 중). 카카오 OIDC 규격은 카카오디벨로퍼스 공식 문서(REST API, 활용하기)와 대조했다. 서버 상태는 지시서에 적힌 설명(루트 레거시 배치, `releases` 없음, `sss_edge`에 `hoga-hoga-1` 연결)을 전제로 했고 서버에는 접속하지 않았다.

## 결론

**P0 0개, P1 3개(그중 1개는 알려진 사항 재기록), P2 6개.** 이 통합 브랜치는 P0 없이 main에 병합할 수 있다. REVIEW-7A의 P1 5건과 REVIEW-7B의 HIGH 2건은 현재 코드에서 모두 해결됐다. 첫 관리형 배포에서 DB 볼륨이나 호가 컨테이너를 지우거나 다시 만드는 경로는 찾지 못했다. 배포는 `--no-deps`로 app과 caddy만 다시 만들고, `down`·`--remove-orphans`·볼륨 명령을 쓰지 않으며, compose의 네트워크·볼륨 정의도 main과 같다. V18 적용 뒤 검증에 실패해도 카카오 전용 회원이 0명이면 legacy로 자동 복구하는 길이 열려 있다. 다만 첫 배포는 호가와 함께 쓰는 Caddy를 새 Caddyfile로 다시 만들면서도 호가 주소는 확인하지 않는다(P1-1). 카카오 탈퇴 재인증은 가짜 서버로만 검증됐고, 운영 체크리스트에 OIDC 활성화와 카카오 환경 변수가 빠져 있다(P1-2). 두 항목은 첫 배포 직전·직후에 손으로 확인하면 위험을 크게 줄일 수 있다.

## P1

### [P1-1] deploy `deploy/release_server.sh:81-94,125` — 첫 관리형 배포가 호가와 함께 쓰는 Caddy를 다시 만들지만 호가 주소는 확인하지 않음
- 근거: `activate()`는 `caddy`를 `--force-recreate`로 다시 만들고(125행), 새 컨테이너는 릴리스 묶음의 `Caddyfile`을 마운트한다. 이 파일의 호가 블록(`deploy/Caddyfile:30-36`, `reverse_proxy hoga:8080`)은 main과 글자 단위로 같아 보존됐다. 하지만 `verify_site()`는 `$base_url`(sss 주소)의 `/api/health/db`, `/`, `/release-id.txt`만 확인한다. 서버 루트의 실제 `Caddyfile`이 저장소와 다르게 손으로 고쳐져 있다면(2026-12-05~07 장애 때 서버에서 직접 고쳤을 가능성) 첫 배포가 그 차이를 덮어쓴다. 그러면 호가가 깨져도 배포는 성공으로 끝나고 자동 복구도 일어나지 않는다. 또 Caddy를 다시 만드는 동안 호가도 잠깐 끊긴다. 자동 복구가 일어나면 한 번 더 끊긴다. 실제 서버 파일과 비교하지 못했으므로 일부는 확인 필요다.
- 제안: (1) 첫 배포 전에 서버에서 `diff ~/sss/Caddyfile <저장소 deploy/Caddyfile>`로 차이가 없는지 확인한다. 또는 `release_server.sh`의 legacy 단계에서 두 파일이 다르면 차이를 출력하고 중단한다. (2) `verify_site`에 호가 호스트 확인을 추가한다. 예: `curl --resolve hoga-158-180-72-47.sslip.io:443:127.0.0.1`로 연결·TLS가 성공하고 5xx가 아닌지 본다. 호스트명은 임의 지정이 아니라 Caddyfile에서 읽는다. (3) 최소한 첫 배포 직후 `curl -I https://hoga-158-180-72-47.sslip.io/`를 손으로 확인하는 단계를 DEPLOY.md에 적는다.

### [P1-2] auth `backend/.../auth/KakaoReauthVerifier.java:16,41-52`, `deploy/.env.serve.example`, `docs/DEPLOY.md` — 실제 카카오 OIDC로 재인증을 확인하지 않았고, 운영 체크리스트에 필수 설정이 빠짐 (확인 필요)
- 근거: 재인증 검증 로직은 OIDC Core §3.1.3.7과 잘 맞는다(nonce, aud, sub=회원번호, exp, auth_time 창, RS256 헤더). 테스트도 경계값 18가지를 가짜 서버로 확인한다(`KakaoClientTest.java:66-68`). 그러나 실제 카카오 응답과는 대조하지 않았다. 카카오 문서는 페이로드 `iss`를 "kauth.kakao.com으로 고정"이라고 적고, 코드는 `https://kauth.kakao.com`과 정확히 일치해야 통과시킨다. OIDC 발급자 표기상 후자일 가능성이 높지만 실제 토큰으로 확인한 근거는 없다. 또 ID 토큰은 콘솔에서 **OpenID Connect를 활성화한 앱**에만 발급된다. 이 조건은 `docs/legal/README.md:15`에만 있다. `.env.serve.example`에는 `KAKAO_REST_API_KEY`·`KAKAO_REDIRECT_URI`·`KAKAO_CLIENT_SECRET`·`LEGAL_CONTACT_*`가 없고, `DEPLOY.md`의 최초 설치·코드 변경 절차에도 없다. 키만 넣고 OIDC를 켜지 않으면 카카오 전용 가입은 되지만 본인 탈퇴는 항상 400 `KAKAO_REAUTH_UNVERIFIED`가 된다. 안전한 쪽으로 실패하므로 보안 문제는 아니다. 하지만 탈퇴 수단이 없는 회원이 생기는 서비스 오류다.
- 제안: 운영 `.env`에 카카오 키를 넣기 전에 테스트 카카오 계정으로 로그인 → 내 정보 → 재인증 → 탈퇴를 한 번 끝까지 해 본다. 실패하면 `KAKAO_REAUTH_UNVERIFIED` 경고 로그로 원인을 확인한다. `.env.serve.example`과 DEPLOY.md에 다섯 환경 변수와 "OIDC 활성화 필수"를 한 줄씩 추가한다. 일반 브라우저와 카카오톡 인앱 브라우저를 각각 확인하는 것을 권한다. `prompt=login`은 인앱 브라우저에서는 제공되지 않는다.

### [P1-3] ops `backend/.../common/MaintenanceCleanupJob.java:29-36` ↔ `docs/api/API_CONTRACT.md:94,446` — 멱등 키 보존 기간이 계약에 없음 (알려진 사항, 재기록)
- 근거: 정리 기준은 `game_records.ended_at`으로부터 7일 지난 종료 게임의 키다(임의 지정). 계약은 "같은 키는 처음 결과를 그대로 다시 반환"이라고만 적어 기간이 없다. `OPERATIONS.md:52`도 "공개 API 문서에 별도 반영해야 한다"고 적었다.
- 제안: 계약 4·9장에 "종료된 게임은 종료 후 7일(임의 지정)이 지나면 재전송 응답을 보장하지 않음"을 한 줄 추가한다.

## P2

- **[P2-1] `deploy/docker-compose.serve.yml:38,62,69` + `application-serve.yml:18` + `docs/DEPLOY.md:59` — 호가 컨테이너가 `sss_edge`에서 `app:8080`에 직접 접근하고 `X-Forwarded-For`를 위조할 수 있다.** `trust-proxy: true`는 edge 네트워크에 Caddy만 있다는 전제에서 안전하다(DEPLOY.md 59행 "같은 Docker 네트워크에 신뢰하지 않는 컨테이너를 붙이지 않는다"). 실제로는 `hoga-hoga-1`이 같은 네트워크에 있다. 호가가 침해되면 공개 인증 IP 제한(카카오 경로 포함)과 관리자 로그인 5회 제한을 우회할 수 있다. 관리 포트 8081은 127.0.0.1에 묶여 있어 안전하다. 호가는 자체 서비스라 P2로 둔다. 제안: Caddy와 호가만 쓰는 별도 네트워크(예: `hoga_edge`, 임의 지정)를 caddy에 추가로 붙이고 호가를 `sss_edge`에서 뗀다. 또는 DEPLOY.md에 호가를 신뢰 구성원으로 명시한다. 네트워크를 바꾸면 compose 네트워크 정의가 달라지므로 첫 배포와 분리해서 진행한다.
- **[P2-2] `deploy/healthcheck.sh:18,37`, `docs/OPERATIONS.md:9,26` ↔ `docs/DEPLOY.md:26` — 점검·운영 명령이 루트 레거시 compose 파일에 기대고 있다.** `ps -q app`/`logs`/`exec`는 프로젝트 이름(`-p sss`)으로 컨테이너를 찾으므로 지금은 릴리스 경로와 상관없이 동작한다. 그런데 DEPLOY.md는 루트 레거시 파일을 "이후 배포에 사용되지 않는다"고 적었다. 운영자가 이 파일을 지우면 healthcheck는 매번 "app container unavailable"로 끝나고 재시작도 하지 않는다. 또 legacy 앱에는 8081 actuator가 없어서, legacy로 롤백했을 때와 첫 배포 전 레거시 상태에서는 5분마다 `FAILED: liveness`가 쌓인다(재시작은 Docker health 기준이라 일어나지 않음). healthcheck는 여전히 `.release.lock`을 보지 않는다(7A P2-13). 제안: `docker ps -q --filter label=com.docker.compose.project=sss --filter label=com.docker.compose.service=app`으로 찾는다. `.release.lock`을 `flock -n`으로 잡지 못하면 건너뛴다. DEPLOY.md에는 "루트 compose로 `up`하지 말고, 파일은 지우지 말 것"을 적는다.
- **[P2-3] `backend/.../common/SecretMasker.java:30-31` — 충돌을 해결하면서 남은 `app.auth.kakao.client-secret` 필드.** REST 키 필드는 `kakaoRestKey` 하나로 잘 합쳐졌다(28-29행). `diagnosticMessage`, `maskedStackTrace`, 확장 정규식도 보존됐다. 다만 이 속성은 저장소 어디에서도 정의하지 않는다. 해롭지는 않으니 지우거나 주석으로 의도를 남긴다.
- **[P2-4] `backend/.../common/RequestObservabilityFilter.java:46-48,70` — 카카오 502/503(`AuthException`)이 ERROR 로그와 stackTrace, 최근 오류 목록에 쌓인다(7A P2-10 미해결).** 코드나 토큰은 새지 않는다(`KakaoClient`가 원래 예외를 버리고, `Exchange.toString`을 덮어씀). 외부 장애 때 잡음만 생긴다. 의도된 `AuthException`은 WARN으로 낮추는 것을 권한다.
- **[P2-5] `deploy/release_server.sh:97-100,142` — 자동 복구 가드의 DB 조회가 `2>/dev/null`이라 거부 사유를 알 수 없다.** DB 컨테이너 자체가 실패 원인이면 조회가 실패하고 복구가 거부된다(의도된 동작). 하지만 화면에는 "호환성을 확인하지 못했습니다"만 나온다. 제안: psql 오류의 첫 줄만 비밀 없이 출력하거나 `~/sss/release.log`에 남긴다.
- **[P2-6] V18 롤백 창의 꼬리(7A P2-7 미해결).** 가드는 "활성 카카오 전용 회원" 수만 본다. legacy가 활성인 동안 탈퇴한 비밀번호+카카오 회원은 `kakao_id`가 남아, 같은 카카오로 재가입하면 `KAKAO_ALREADY_LINKED`가 난다. 롤백한 뒤 다시 배포할 때 `UPDATE users SET kakao_id = NULL WHERE deleted_at IS NOT NULL AND kakao_id IS NOT NULL`을 점검하라고 DEPLOY.md "롤백 후 기능 호환 확인"에 한 줄 추가한다.

## 이전 리뷰 지적 해결 여부

| 출처 | 지적 | 현재 상태 | 근거 |
|---|---|---|---|
| 7A P1-1 | 관리형 전환 뒤 load_data.ps1이 레거시로 재생성 | 해결 | `load_data_server.sh:21-23,29,57` `current`가 있으면 prepare·restore 모두 중단. DEPLOY.md 54행 |
| 7A P1-2 | `/v2/user/me` POST `property_keys=[]` | 해결 | `KakaoClient.java:83-84` 파라미터 없는 GET + Bearer |
| 7A P1-3 | `ALREADY_MEMBER`가 동의 뒤에 나오고 계약에 없음 | 해결 | `AuthService.kakao` 회원 검사가 동의 검사보다 먼저. 계약 10장에 명시. 테스트 `existingMemberUsingUnlinkedKakaoGetsConflictBeforeConsent` |
| 7A P1-4 | CSP에 daumcdn 없음 | 해결(Report-Only) | `Caddyfile:5` `*.daumcdn.net` 임시 허용. 강제 전환 전 확인 절차는 OPERATIONS.md 67-71행 |
| 7A P1-5 | 5xx 스택이 남지 않음 | 해결 | `RequestObservabilityFilter.java:70` 마스킹 stackTrace(원인 5개·프레임 32개, 임의 지정) |
| 7A P2-1 | SecretMasker 병합 충돌 | 해결 | 필드 하나로 통합. 남은 미사용 필드는 P2-3 |
| 7A P2-2 | 전역 state 상한 4,096 | 미해결(수용 가능) | `KakaoLogin.java:20,100-104`. 탈퇴 확인 토큰도 같은 상한을 공유 |
| 7A P2-3 | 카카오 전용 회원이 닉네임만으로 탈퇴 | 해결 | OIDC 재인증 + 세션에 묶인 1회용 5분 `deletionToken` |
| 7A P2-4 | `findByKakaoForUpdate`에 role 조건 없음 | 미해결 | `AuthRepository.java:38-39` |
| 7A P2-5 | 카카오 흐름이 IP 20회를 공유 | 미해결(계약에 명시됨) | 계약 5장 "합산 10분 20회" |
| 7A P2-6 | 다른 탭 게스트 토큰 → INVALID_KAKAO_STATE | 수용 | 안전한 쪽으로 실패 |
| 7A P2-7 | V18 롤백 창의 kakao_id 꼬리 | 부분 | 카카오 전용 회원 롤백 가드는 추가. 꼬리는 P2-6 |
| 7A P2-8 | 탈퇴 후 비밀번호 해시 보관 | 미해결(범위 밖, 사용자 승인 필요) | — |
| 7A P2-9 | 처리방침 누락(지도 SDK·Google Fonts IP 전달, 게스트, 14세 미만) | 미해결 | `Legal.tsx`에 관련 문구 없음 |
| 7A P2-10 | 카카오 502/503이 ERROR로 기록 | 미해결 | P2-4 |
| 7A P2-11 / 7B LOW | 외부 `X-Request-Id`를 그대로 사용 | 부분 | 형식 검사 + 설정 비밀과 같으면 거부(`RequestObservabilityFilter.java:39`). Caddy에서 지우지는 않음 |
| 7A P2-12 | HSTS 1년 | 유지(임의 지정) | `>`(defer)로 Spring의 `includeSubDomains` HSTS를 덮어씀 |
| 7A P2-13 | healthcheck와 배포 잠금 미공유 | 미해결 | P2-2 |
| 7A P2-14 | 서버 안 헤어핀 HTTPS | 해결 | `release_server.sh:27` `--resolve host:port:127.0.0.1`, `--noproxy '*'` |
| 7A P2-15 | `-Force`가 더러운 작업트리도 우회 | 미해결(문서 경고만) | `deploy_server.ps1:62,109` |
| 7B HIGH | StageOnly가 기존 DB 볼륨을 새 DB로 오인 | 해결 | `release_server.sh:213-241` compose가 해석한 실제 볼륨 이름으로 존재 확인. 복원은 데이터가 있으면 거부(`load_data_server.sh:111-117`) |
| 7B HIGH | 카카오 연결에 재인증 없음 | 해결 | `KakaoLogin.java:51` `confirmLinkPassword`. 아이디 로그인과 잠금 집계 공유 |
| 7B MED | 해제 뒤 카카오 세션 유지 | 해결 | `AuthService.unlinkKakao` 현재 세션 외 모두 폐기 |
| 7B MED | 카카오 전용 탈퇴가 재인증이 아님 | 해결 | `daa85f9` OIDC ID 토큰 검증 |
| 7B MED | 멱등 키 정리와 계약 | 부분 | 종료 시각 기준으로 변경됨. 계약 미반영은 P1-3 |
| 7B MED | DB 장애 때 JVM 반복 재시작 | 해결 | DB 실패는 기록만 하고, liveness 실패 + Docker unhealthy일 때만 재시작 |
| 7B MED | 공개 확인이 다른 서버에서도 성공 | 해결 | 루프백 `--resolve` + `/release-id.txt` 본문·상태 바이트 비교(SPA 폴백 거부) |
| 7B MED | DB 전진 뒤 옛 앱으로 롤백해도 성공 처리 | 부분 | 카카오 전용 회원 가드(`release_server.sh:102-118`). 다른 기능 호환은 DEPLOY.md 경고 |
| 7B MED | 초기 설치 실패 시 재실행 불가 | 해결 | `.bootstrap` 원자 이동, 같은 SHA·토큰·볼륨 라벨로 재개 |
| 7B MED | 연락처 없이 필수 동의 | 미해결 | compose 기본값이 빈 값이고 가입은 계속 가능. P1-2 체크리스트에 함께 넣기를 권함 |
| 7B LOW | 재시작 시 카카오 진행 중 흐름 끊김 | 수용(문서화) | `docs/legal/README.md` |

## 확인한 항목(문제 없음)

- **OIDC 재인증(`daa85f9`)**: nonce는 reauth 요청마다 UUID로 만들고 state(1회용·10분·사용자·세션 결합)에 함께 보관한다. ID 토큰은 서버가 토큰 엔드포인트에서 직접 받은 것만 쓴다. 서명 검증 생략의 근거(OIDC Core §3.1.3.7-6)가 코드 주석과 계약에 모두 적혀 있다. `aud`는 문자열과 배열을 모두 처리하고, 배열에 문자열이 아닌 값이 있으면 거부한다. `sub`는 `/v2/user/me`의 회원번호와 일치해야 한다. `auth_time`은 state 발급 −30초부터 현재 +30초까지만 허용해 `prompt=login`이 무시된 경우(카카오톡 인앱)를 거른다. 파싱 예외는 삼키고 토큰 원문을 로그·응답에 남기지 않는다. 카카오 문서상 `scope`를 생략하면 OIDC 활성화 앱은 별도 조치 없이 ID 토큰을 받으므로 `scope=openid`가 없어도 된다.
- **탈퇴 확인 토큰**: 해시로만 보관하고 사용자·세션에 묶인다. 5분짜리 1회용이며, 같은 세션에서 새로 발급하면 이전 토큰은 무효가 된다. 비밀번호 회원은 이 경로를 쓸 수 없다(`requireKakaoWithdrawal`). `AuthService.delete`는 비밀번호가 없는 회원에게 검증된 kakaoId 일치를 요구한다.
- **권한(P0-8)**: kakao authorize·callback만 permitAll이다. `/api/auth/me/kakao`와 `/api/auth/me`는 인증이 필요하다. 게스트 전환은 요청자 본인 행만 바꾼다.
- **Flyway(P0-3)**: diff의 마이그레이션 변경은 새 파일 `V18` 하나다. V1~V17은 수정하지 않았다. 저장소에 Flyway 설정 재정의가 없어 기본 `ignoreMigrationPatterns=*:future`가 적용되므로 legacy 앱은 V18이 적용된 DB에서도 기동한다. V18 CHECK는 이전 조건보다 넓다. `kakao_id` 컬럼은 V18 이전부터 있으므로 롤백 가드의 컬럼 조회는 1을 돌려주고, 카카오 전용 회원이 0명이면 복구를 허용한다.
- **골든·비밀값(P0-1·2)**: `backend/src/test/resources` 변경 없음. diff에서 실제 키 형태의 값은 찾지 못했다. 테스트는 무작위 UUID를 aud·키로 쓴다. 배포 묶음에 `.env`가 없다.
- **첫 관리형 배포 경로**: 루트 레거시 파일이 모두 있고 루프백 Caddy로 `/api/health/db`·`/`가 200일 때만 진행한다. 실패하면 아무것도 바꾸지 않고 중단한다. legacy 사본은 복사만 하고 원본은 그대로 둔다. 배포 전 `pg_dump`가 실패하면 서비스를 바꾸기 전에 중단한다. app·caddy만 `--no-deps --force-recreate`로 다시 만든다. db 컨테이너, `sss_db_data`·`caddy_data`(인증서) 볼륨, `sss_edge` 네트워크는 정의가 main과 같아 그대로 유지된다. `down`·`--remove-orphans`·`volume rm`이 없다. 호가는 다른 compose 프로젝트라 고아 정리 대상도 아니다. 백업 실패 뒤에도 `current=legacy`만 기록되고 실행 중인 컨테이너와 내용이 같다.
- **릴리스 식별**: `release-id.txt`는 작업 복사본의 dist에만 줄바꿈 없이 기록된다. 서버는 묶음 압축을 푼 직후와 활성화 뒤 두 번 바이트 단위로 대조한다. `release-features`는 빌드한 작업트리가 아니라 대상 커밋 트리에서 V18이 있는지 보고 만든다.
- **StageOnly·load_data**: 현재 서버처럼 루트 파일이 있으면 StageOnly는 거부한다. load_data는 `current`가 생긴 뒤에는 `-ConfirmOverwrite`로도 거부한다. 데이터가 있는 비관리형 대상은 앱을 멈춘 뒤 다시 확인하고, 새 백업이 성공해야만 단일 트랜잭션으로 복원한다.
- **compose 사용 일관성**: release·rollback·load_data는 모두 `-p sss --project-directory <선택한 디렉터리> --env-file ~/sss/.env`를 쓴다. healthcheck와 OPERATIONS 명령은 프로젝트 이름으로 찾는 `ps`·`logs`·`exec`만 써서 경로가 달라도 결과가 같다(파일 의존은 P2-2). compose 앱 healthcheck와 cron 생존 점검은 모두 `127.0.0.1:8081/actuator/health/liveness`다. 관리 포트는 publish하지 않고 Caddy가 `/actuator*`에 404를 준다.
- **보안 헤더·CSP와 다른 브랜치의 상호작용**: Thymeleaf 공유·관리자 템플릿에 인라인 `<script>`·이벤트 속성·`javascript:`가 없다. 인라인 style은 `'unsafe-inline'`으로 허용된다. CSP는 Report-Only라 아무것도 차단하지 않는다. 카카오 인가는 최상위 이동(`window.location.assign`)이라 CSP와 `form-action`의 영향을 받지 않는다. 콜백 경로 `/auth/kakao/callback`은 `@backend` 매처에 걸리지 않고 SPA로 간다. 콜백은 `replaceState`로 code·state를 지운다. Referrer-Policy 때문에 외부로는 origin만 전달된다. 보안 헤더는 sss 사이트 블록에만 있어 호가 응답에는 붙지 않는다.
- **IP 제한**: 기본값과 `application.yml` 양쪽에 카카오 authorize·callback 경로가 들어 있다. 관리자 로그인은 별도 버킷(5회)이다. 카카오 401은 프론트에서 `authrequired` 이벤트를 띄우지 않는다.
- **정리 배치와 auth**: 배치는 `auth_sessions`(만료 또는 폐기 뒤 7일)와 종료 게임의 멱등 키만 지운다. 카카오 state와 탈퇴 확인 토큰은 DB 테이블이 아닌 JVM 메모리에 있고 `KakaoLogin.purgeExpired`(1분, 임의 지정)가 정리하므로 배치와 겹치지 않는다. 해제·탈퇴로 폐기된 세션도 같은 기준으로 지워진다. 게임·기록·게시판은 삭제 대상이 아니다.
- **SecretMasker 병합**: auth의 카카오 시크릿, REST 키와 ops의 `diagnosticMessage`, `maskedStackTrace`, 라벨 정규식(`code`·`state`·`id_token` 포함)이 한 파일에 공존한다. `mask()` 대상 배열에 REST 키가 한 번만 들어 있다.
- **main Caddyfile 호가 블록**: `git diff main integrate/TASK-015 -- deploy/Caddyfile`은 sss 블록 안의 추가만 보여 준다. 호가 블록(`/metrics` 404, `reverse_proxy hoga:8080`)은 그대로다.
