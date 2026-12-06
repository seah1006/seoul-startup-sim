# 운영 감시와 정리

## 로그와 최근 오류

`serve` 프로필은 Spring Boot의 Logstash 형식으로 JSON 한 줄씩 표준 출력에 기록합니다. 앱 요청의 `X-Request-Id`는 응답 헤더와 MDC의 `requestId`에 들어갑니다. 헤더가 없거나 허용 문자·길이에 맞지 않으면 UUID를 생성합니다. 허용 형식은 UUID 또는 ASCII 영숫자·`_`·`-` 1~32자(임의 지정)입니다. 요청 ID에 개인정보나 인증값을 넣지 마세요.

```bash
cd ~/sss
docker compose -p sss -f docker-compose.serve.yml logs --tail=100 --no-log-prefix app
```

예시(임의 지정, 관련 필드만 표시):

```json
{"level":"ERROR","message":"요청 처리 실패","requestId":"ops-fixture","httpStatus":500,"path":"/api/ops-fixture/{id}","exceptionType":"IllegalStateException","errorMessage":"**** (예외 메시지 숨김)"}
```

관리자 로그인 후 **최근 오류**(`/admin/errors`)에서 앱의 HTTP 5xx 최신 200건(임의 지정)을 확인합니다. KST 시각, HTTP 상태, 경로 패턴, 요청 ID, 예외 종류, 마스킹된 메시지를 최신순으로 표시합니다. 원문 예외 메시지에는 알 수 없는 인증값이 섞일 수 있어 전부 숨깁니다. 쿼리, 요청 본문·헤더, 실제 경로 변수는 보관하지 않습니다. DB에 쓰지 않으며 앱 재시작 시 사라지고 인스턴스별로 기록됩니다. Caddy 자체 5xx와 HTTP 요청 밖에서 발생한 오류는 목록 대상이 아닙니다.

## Actuator와 서버 자체 점검

운영에서 Actuator는 앱 컨테이너의 `127.0.0.1:8081`(임의 지정)에만 바인딩합니다. `/actuator/health`의 전체·DB 등 컴포넌트 상태만 허용하고 세부 정보, 링크 목록, metrics, env 등은 노출하지 않습니다. 관리 포트를 publish하지 않고 Caddy에서도 `/actuator`와 하위를 404로 응답합니다. 기존 공개 `/api/health/db`는 그대로 사용합니다.

```bash
cd ~/sss
docker compose -p sss -f docker-compose.serve.yml exec -T app bash -ec 'exec 3<>/dev/tcp/127.0.0.1/8081; printf "GET /actuator/health HTTP/1.0\r\nHost: localhost\r\n\r\n" >&3; cat <&3'
```

cron은 5분마다(임의 지정) 앱 컨테이너 안에서 `/api/health/db`를 확인합니다. HTTP 200이 아니면 `~/sss/healthcheck.log`에 실패를 남깁니다. 앱 컨테이너가 Docker healthcheck 기준 `unhealthy`일 때만 앱을 재시작합니다. DB와 Caddy는 재시작하지 않습니다. `flock`으로 점검이 겹치지 않게 하며 로그는 1MiB 초과 시 마지막 1,000줄을 남깁니다(임의 지정). Docker 조회·프로브·상태 검사에는 10초, 재시작 명령에는 45초 제한을 둡니다(임의 지정). 이 점검은 서버 내부용이므로 Caddy/TLS 장애와 서버 자체 중단은 잡지 못합니다.

아래는 메인 운영자가 실행할 명령입니다. 초기에는 서버에 `cron`, `flock`, `timeout`, Docker Compose가 있어야 합니다. `cron`이 없다면 먼저 `sudo apt-get install -y cron`을 실행합니다.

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

운영에서 매일 03:30 KST(임의 지정)에 실행합니다. `auth_sessions`에서 만료 시점 또는 폐기 시점이 7일 지난 행, `idempotency_keys`에서 게임이 종료(`games.status <> PLAYING`)됐고 생성 시점이 7일 지난 행을 삭제합니다(7일 임의 지정, 기준 시각과 같은 행은 다음 실행 대상). 진행 중인 게임의 멱등 키는 종류와 관계없이 모두 보존합니다. 게임, 유저, 결산·장부, 게시판, `challenge_requests`·`weekly_requests` 등 별도 생성 멱등 기록은 삭제하지 않습니다. 배치가 사용하는 PostgreSQL advisory lock 키는 `2026120603`(임의 지정)입니다. 잡은 전용 연결로 잠금을 유지하고, 삭제는 다른 연결에서 5,000행 단위(임의 지정)로 커밋합니다. 다른 요청이 잠근 행은 다음 실행에서 다시 확인합니다. 정상 종료 시 각 테이블의 삭제 건수와 실행 여부를 로그에 남깁니다.

`frontend/src/api/client.ts`의 진행·전환점 선택·매각은 호출마다 새 UUID를 쓰고, 같은 HTTP 호출 재시도에서만 키를 다시 씁니다. 키를 로컬 저장소에 보관하지 않으며 버전 충돌 시 최신 게임을 다시 읽습니다. 같은 조건 도전·주간 도전이 화면의 `useRef`에 보관하는 키는 별도 테이블이므로 영향이 없습니다. 이에 따라 게임을 7일 넘게 멈춰도 공식 프론트는 이어갈 때 새 키를 사용합니다. 외부 클라이언트가 종료된 게임에서 7일 넘게 지난 키를 재전송하면 최초 응답 재전송을 보장하지 않습니다. 진행·매각은 `expectedVersion`으로 방어합니다. 전환점 선택에는 버전 조건이 없고 같은 정의가 재발동하면 `optionId`가 재사용됩니다. 진행 중 선택 키를 지우면 오래된 동일 요청이 다음 전환점을 확정할 수 있어, 규칙을 단순하게 유지하며 진행 중 키를 전부 보존합니다. 단점은 장기간 중단된 게임의 키도 남는다는 점입니다. 종료한 게임은 다시 선택할 수 없으므로 오래된 키를 정리합니다. 공개 API 문서에는 이 재응답 기간을 별도 반영해야 합니다.

## 보안 헤더와 의존성 업데이트

- HSTS: `max-age=31536000`(1년, 임의 지정), `includeSubDomains`·preload 없음. 운영 HTTPS 전용으로 소비합니다.
- `Permissions-Policy`: 카메라·마이크·위치·결제 차단. 지도 화면은 지도 좌표 클릭을 사용하며 브라우저 위치 권한은 사용하지 않습니다.
- CSP: 우선 `Content-Security-Policy-Report-Only`. 위반 수집 API를 두지 않으므로 배포 후 브라우저 Console/Network에서 확인합니다. 확인할 화면은 지도 진입·이동·확대·점포 마커, 공유 카드, 관리자 로그인과 최근 오류입니다. SDK가 실행 중 자동 추가하는 주소까지 확인한 뒤에만 강제 정책으로 전환합니다.
- `self`: Vite 번들(`frontend/index.html`), 같은 출처 API(`/api`), 관리자 `/admin.css` 및 공유 `/og/*`. 인라인 스타일은 React·지도 SDK의 동적 스타일 및 공유 템플릿(`templates/share`)에 필요합니다. `data:`·`blob:`는 이미지에만 허용한 초기 호환 후보(임의 지정)로, 브라우저 확인 후 불필요하면 제거합니다. 인라인 스크립트·`unsafe-eval`은 허용하지 않습니다.
- `https://dapi.kakao.com`: `frontend/src/components/AreaMap.tsx`의 지도 SDK(스크립트와 네트워크). `https://*.kakaocdn.net`: SDK가 자동으로 읽는 추가 스크립트·지도 타일·이미지·네트워크. [카카오맵 공식 공지](https://devtalk.kakao.com/t/api-daumcdn-net/152465)가 해당 와일드카드를 안내하고 기존 `*.daumcdn.net` 제공 종료를 예고했습니다. 코드가 직접 쓰지 않는 StaticMap, 로드뷰, 우편번호는 추가하지 않았습니다.
- `https://fonts.googleapis.com` 스타일, `https://fonts.gstatic.com` 글꼴: 프론트 `style.css`와 `templates/share/game.html`에서 Google Fonts를 가져옵니다. 관리자 Thymeleaf는 자체 CSS만 씁니다. `xmlns:th`는 리소스 요청이 아닙니다.
- 카카오 로그인은 브라우저 최상위 이동과 서버 간 요청이므로 CSP에 인가·토큰 호스트를 추가하지 않습니다.
- 관리자 `POST /admin/login`은 인증 처리 전 IP당 10분에 5회(5회 임의 지정), 초과 시 429와 `Retry-After`. 성공·실패 관계없이 계수하며 공개 로그인 경로와 버킷을 분리합니다. 앱이 비공개인 구조를 전제로, Caddy가 XFF를 덮고 외부 `Forwarded`를 제거합니다. 재시작 시 카운터가 초기화되고 여러 인스턴스 사이 공유되지 않습니다. 프록시를 제외한 앱 포트를 노출하지 마세요.
- Dependabot: 백엔드 Gradle, 프론트 npm, GitHub Actions를 주 1회 확인하고 생태계별 버전 업데이트 PR을 최대 3개(임의 지정)로 제한합니다. GitHub 보안 업데이트 PR에는 별도 GitHub 정책이 적용됩니다.
