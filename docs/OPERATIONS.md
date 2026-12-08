# 운영 감시와 정리

## 로그와 최근 오류

`serve` 프로필은 Spring Boot의 Logstash 형식으로 JSON 한 줄씩 표준 출력에 기록합니다. 앱 요청의 `X-Request-Id`는 응답 헤더와 MDC의 `requestId`에 들어갑니다. 헤더가 없거나 허용 문자·길이에 맞지 않으면 UUID를 생성합니다. 허용 형식은 UUID 또는 ASCII 영숫자·`_`·`-` 1~32자(임의 지정)입니다. 요청 ID에 개인정보나 인증값을 넣지 마세요.

```bash
cd ~/sss
docker compose -p sss -f docker-compose.serve.yml logs --tail=100 --no-log-prefix app
```

예시(임의 지정, 관련 필드만 표시):

```json
{"level":"ERROR","message":"요청 처리 실패","requestId":"ops-fixture","httpStatus":500,"path":"/api/ops-fixture/{id}","exceptionType":"IllegalStateException","errorMessage":"**** (예외 메시지 숨김)","stackTrace":"java.lang.IllegalStateException: password=****\n\tat example.Probe.fail(Probe.java:42)"}
```

관리자 로그인 후 **최근 오류**(`/admin/errors`)에서 앱의 HTTP 5xx 최신 200건(임의 지정)을 확인합니다. KST 시각, HTTP 상태, 경로 패턴, 요청 ID, 예외 종류, 마스킹된 메시지를 최신순으로 표시합니다. 화면에서는 예외 메시지 원문을 숨깁니다. 상세 원인은 화면의 요청 ID로 `docker compose -p sss -f docker-compose.serve.yml logs --no-log-prefix app | grep -F -- '"requestId":"<요청 ID>"'`에서 찾습니다. 5xx에 예외가 있으면 ERROR의 `stackTrace`에 마스킹한 메시지·클래스·프레임을 남깁니다. 설정 비밀값·인증 헤더 값·이름이 지정된 민감값을 가리며, DB 예외와 4,096자를 넘는 메시지의 원문은 숨깁니다. 원인 체인 5개, 원인당 32프레임까지 기록합니다(모두 임의 지정). 쿼리, 요청 본문·헤더, 실제 경로 변수는 보관하지 않습니다. DB에 쓰지 않으며 앱 재시작 시 사라지고 인스턴스별로 기록됩니다. Caddy 자체 5xx와 HTTP 요청 밖에서 발생한 오류는 목록 대상이 아닙니다.

## Actuator와 서버 자체 점검

운영에서 Actuator는 앱 컨테이너의 `127.0.0.1:8081`(임의 지정)에만 바인딩합니다. `/actuator/health`의 전체·DB 등 컴포넌트 상태만 허용하고 세부 정보, 링크 목록, metrics, env 등은 노출하지 않습니다. 관리 포트를 publish하지 않고 Caddy에서도 `/actuator`와 하위를 404로 응답합니다. 내부 `/actuator/health/liveness`에는 DB를 넣지 않습니다. 기존 공개 `/api/health/db`는 그대로 사용합니다.

```bash
cd ~/sss
docker compose -p sss -f docker-compose.serve.yml exec -T app bash -ec 'exec 3<>/dev/tcp/127.0.0.1/8081; printf "GET /actuator/health HTTP/1.0\r\nHost: localhost\r\n\r\n" >&3; cat <&3'
```

cron은 5분마다(임의 지정) Docker 레이블 `com.docker.compose.project=sss`, `com.docker.compose.service=app`으로 실행 중인 앱을 찾아 DB와 JVM을 따로 확인합니다. 루트 Compose 파일은 필요하지 않습니다. `/api/health/db`가 200이 아니면 `~/sss/healthcheck.log`에만 기록하고, 그 결과로는 앱을 재시작하지 않습니다. Docker healthcheck 명령에 `liveness`가 없는 레거시 앱은 DB 상태만 관측하고 재시작하지 않습니다. 그 외에는 내부 `/actuator/health/liveness` 요청이 실패하고 Docker도 앱을 `unhealthy`로 판단한 경우에만 앱을 재시작합니다. DB와 Caddy는 재시작하지 않습니다. `flock`으로 중복 점검을 막고 배포·롤백과 `.release.lock`도 공유합니다. 로그는 1MiB 초과 시 마지막 1,000줄을 남깁니다(임의 지정). Docker 조회·프로브·상태 검사에는 10초, 재시작 명령에는 45초 제한을 둡니다(임의 지정). 이 점검은 서버 내부용이므로 Caddy/TLS 장애와 서버 자체 중단은 잡지 못합니다.

아래는 메인 운영자가 실행할 명령입니다. 서버에는 `cron`, `flock`, `timeout`, Docker CLI가 필요합니다. 설치 스크립트가 등록하는 경로는 `$HOME/sss/healthcheck.sh`로 고정되어 있으므로 표준 설치에서는 배포 루트(`~/sss`)에 복사합니다. 별도 배포 디렉터리라면 점검 파일을 그 디렉터리에 두고 cron 경로를 직접 맞춰야 배포 잠금을 공유합니다. `cron`이 없다면 먼저 `sudo apt-get install -y cron`을 실행합니다.

```powershell
scp -i $key deploy/healthcheck.sh deploy/install_healthcheck_cron.sh "${server}:sss/"
```

```bash
cd ~/sss
sudo systemctl enable --now cron
chmod 700 healthcheck.sh install_healthcheck_cron.sh
bash ./healthcheck.sh
bash ./install_healthcheck_cron.sh
crontab -l | grep '# sss-app-healthcheck$'
```

설치 스크립트는 배포 계정의 기존 crontab에서 자체 표식 줄만 교체합니다. 수동 점검도 앱이 `unhealthy`이면 재시작할 수 있습니다. 반복 재시작이 보이면 앱, DB 로그와 `docker compose … ps`를 함께 확인합니다.

## 운영 데이터 정리

운영에서 매일 03:30 KST(임의 지정)에 실행합니다. `auth_sessions`에서 만료 시점 또는 폐기 시점이 7일 지난 행, `idempotency_keys`에서 게임이 종료됐고 `game_records.ended_at`으로부터 7일이 지난 게임의 키를 삭제합니다(7일 임의 지정, 기준 시각과 같은 행은 다음 실행 대상). 키 생성일은 보지 않으므로 오래 플레이해 오늘 종료한 게임도 종료 후 7일간 최초 응답을 다시 받을 수 있습니다. 진행 중인 게임과 종료 기록이 없는 게임은 모든 키를 보존합니다. 게임, 유저, 결산·장부, 게시판, `challenge_requests`·`weekly_requests` 등 별도 생성 멱등 기록은 삭제하지 않습니다. 배치가 사용하는 PostgreSQL advisory lock 키는 `2026120603`(임의 지정)입니다. 잡은 전용 연결로 잠금을 유지하고, 삭제는 다른 연결에서 5,000행 단위(임의 지정)로 커밋합니다. 다른 요청이 잠근 행은 다음 실행에서 다시 확인합니다. 정상 종료 시 각 테이블의 삭제 건수와 실행 여부를 로그에 남깁니다.

`frontend/src/api/client.ts`의 진행·전환점 선택·매각은 호출마다 새 UUID를 쓰고, 같은 HTTP 호출 재시도에서만 키를 다시 씁니다. 키를 로컬 저장소에 보관하지 않으며 버전 충돌 시 최신 게임을 다시 읽습니다. 같은 조건 도전·주간 도전이 화면의 `useRef`에 보관하는 키는 별도 테이블이므로 영향이 없습니다. 이에 따라 게임을 7일 넘게 멈춰도 공식 프론트는 이어갈 때 새 키를 사용합니다. 외부 클라이언트가 종료 시각부터 7일이 지난 게임의 키를 재전송하면 최초 응답 재전송을 보장하지 않습니다. 진행·매각은 `expectedVersion`으로 방어합니다. 전환점 선택에는 버전 조건이 없고 같은 정의가 재발동하면 `optionId`가 재사용됩니다. 진행 중 선택 키를 지우면 오래된 동일 요청이 다음 전환점을 확정할 수 있어, 규칙을 단순하게 유지하며 진행 중 키를 전부 보존합니다. 단점은 장기간 중단된 게임의 키도 남는다는 점입니다. 종료한 게임은 다시 선택할 수 없으므로 오래된 키를 정리합니다. 이 재응답 기간은 API 계약 v1.7(2절 `advance`의 재전송 보장 기간)에 반영했습니다(2026-12-08 사용자 결정).

## 보안 헤더와 의존성 업데이트

- HSTS: `max-age=31536000`(1년, 임의 지정), `includeSubDomains`·preload 없음. 운영 HTTPS 전용으로 소비합니다.
- `Permissions-Policy`: 카메라·마이크·위치·결제 차단. 지도 화면은 지도 좌표 클릭을 사용하며 브라우저 위치 권한은 사용하지 않습니다.
- CSP: `Content-Security-Policy-Report-Only`로 시작합니다. 위반 수집 API가 없으므로 아래의 브라우저 확인을 마친 뒤에만 강제 정책으로 전환합니다.
- `self`: Vite 번들(`frontend/index.html`), 같은 출처 API(`/api`), 관리자 `/admin.css` 및 공유 `/og/*`. 인라인 스타일은 React·지도 SDK의 동적 스타일 및 공유 템플릿(`templates/share`)에 필요합니다. `data:`·`blob:`는 이미지에만 허용한 초기 호환 후보(임의 지정)로, 브라우저 확인 후 불필요하면 제거합니다. 인라인 스크립트·`unsafe-eval`은 허용하지 않습니다.
- `https://dapi.kakao.com`: `frontend/src/components/AreaMap.tsx`의 지도 SDK 로더. [공식 Web API 가이드](https://apis.map.kakao.com/web/guide)와 [지도 생성 예제](https://apis.map.kakao.com/web/sample/basicMap)도 같은 로더를 사용합니다. 공식 예제의 HTML과 SDK 응답에서 `t1.kakaocdn.net`(코어 스크립트 `kakao.js`·정적 리소스), `mts.kakaocdn.net`(`ROADMAP`·`ROADMAP_HD` 타일)을 확인했습니다. 같은 SDK 설정에서 `map.kakaocdn.net`은 스카이뷰, `ctt-image.kakaocdn.net`은 교통 이미지, `ssl.kakaocdn.net`은 터널링에 사용합니다. 이 설정을 우리 지도 화면에서 모두 실제로 호출한다는 뜻은 아닙니다. 직접 호출하지 않고 `https://*.kakaocdn.net`으로 허용합니다. SDK 설정에 있더라도 우리 코드가 사용하지 않는 StaticMap(`spi.map.kakao.com`), 로드뷰, 우편번호 기능용 별도 출처는 추가하지 않습니다.
- `https://*.daumcdn.net`: [공식 전환 공지](https://devtalk.kakao.com/t/api-daumcdn-net/152465)에 따르면 2026-12-01부터 기존 제공이 종료될 수 있습니다. 공식 예제에서 받은 현재 SDK 응답에는 없지만, 운영 키와 실제 지도 동작에서 잔존 요청이 없는지는 확인하지 못했습니다. `script-src`·`img-src`·`connect-src`의 Report-Only 호환 목록에만 임시로 넣었습니다(임의 지정). 실제 요청이 없음을 확인하면 강제 전환 전에 제거합니다.
- `https://fonts.googleapis.com` 스타일, `https://fonts.gstatic.com` 글꼴: 프론트 `style.css`와 `templates/share/game.html`에서 Google Fonts를 가져옵니다. 관리자 Thymeleaf는 자체 CSS만 씁니다. `xmlns:th`는 리소스 요청이 아닙니다.
- 카카오 로그인은 브라우저 최상위 이동과 서버 간 요청이므로 CSP에 인가·토큰 호스트를 추가하지 않습니다.
- 관리자 `POST /admin/login`은 인증 처리 전 IP당 10분에 5회(5회 임의 지정), 초과 시 429와 `Retry-After`. 성공·실패 관계없이 계수하며 공개 로그인 경로와 버킷을 분리합니다. 앱이 비공개인 구조를 전제로, Caddy가 XFF를 덮고 외부 `Forwarded`를 제거합니다. 재시작 시 카운터가 초기화되고 여러 인스턴스 사이 공유되지 않습니다. 프록시를 제외한 앱 포트를 노출하지 마세요.
- Dependabot: 백엔드 Gradle, 프론트 npm, GitHub Actions를 주 1회 확인하고 생태계별 버전 업데이트 PR을 최대 3개(임의 지정)로 제한합니다. GitHub 보안 업데이트 PR에는 별도 GitHub 정책이 적용됩니다.

### CSP 강제 전환 전 브라우저 확인

1. 실제 지도 키가 설정된 배포 브라우저에서 개발자 도구(`F12`)를 열고 **Network**에서 `Preserve log`와 `Disable cache`를 켠 뒤 새로고침합니다. 새 세션에서 지도 진입, 드래그, 확대·축소, 상권 클릭, 점포 마커 표시를 확인합니다.
2. Network에서 `dapi.kakao.com`, `kakaocdn.net`, `daumcdn.net`을 각각 검색합니다. 호스트·리소스 종류·상태·Initiator만 기록합니다. SDK 키가 붙는 전체 URL이나 인증 쿼리를 복사하지 마세요. `daumcdn.net`이 보이면 어떤 기능이 어떤 리소스를 요청했는지 먼저 확인합니다. 임시 허용 때문에 이 호스트의 요청은 Console 위반으로 나오지 않습니다.
3. **Console**에서 모든 로그 수준을 켜고 `Content Security Policy` 또는 `report-only`로 검색합니다. 관리자 로그인·최근 오류, 공유 카드도 열어 스타일·글꼴·이미지와 CSP 경고를 확인합니다. 경고가 있으면 실제 필요한 출처와 차단 지시문을 맞춰 수정하고 다시 점검합니다. 필요한 기능이 모두 정상이고 대체 가능한 임시 허용을 제거한 설정에서도 경고가 없을 때만 헤더를 `Content-Security-Policy`로 바꿉니다.
