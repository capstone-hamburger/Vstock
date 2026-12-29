# Vstock Frontend

Vstock 웹 클라이언트. 기존 프로토타입(spring-prototype/web)의 React 화면·CSS·SVG 차트를 가져와 현재 팀 백엔드 API에 연결했다.

공통 컨벤션(브랜치/커밋/이슈/PR)은 루트 [README.md](../README.md), 협업 프로세스는 루트 [CONTRIBUTING.md](../CONTRIBUTING.md)를 참고한다.

---

## 기술 스택

| 항목 | 버전 |
| --- | --- |
| Node.js | 22.12 이상 |
| React | 19.2.0 |
| Vite | 7.1.7 |

별도 UI 라이브러리 없이 원본의 `styles.css`(반응형 포함)와 SVG 차트를 그대로 쓴다.

## 설치 / 실행 / 빌드

모든 명령은 `frontend/`에서 실행한다.

```bash
npm install
npm run dev      # http://localhost:5173
npm test         # node --test tests/*.test.mjs
npm run build    # dist/ 에 생성
```

개발 서버는 `http://localhost:5173`으로 연다.

## 환경변수

| 이름 | 기본값 | 설명 |
| --- | --- | --- |
| `VITE_API_TARGET` | `http://localhost:8080` | 개발 서버가 `/auth`, `/competitions`, `/orders`, `/stocks`, `/users`, `/stream`을 넘길 백엔드 주소 |

다른 포트의 백엔드를 쓰려면 `VITE_API_TARGET=http://localhost:18080 npm run dev`처럼 지정한다.

## 디렉터리 구조

```
src/
├── main.jsx              # 진입점. ?presentation= 이면 발표용 화면
├── App.jsx               # 로그인 상태, 화면 전환, 주문·취소 모달
├── Presentation.jsx      # 발표용 화면 (가상 데이터, 서버 미연결)
├── presentation.mjs      # 발표용 가상 데이터
├── hooks.js              # 종목·현재가·봉 데이터 훅 (REST 스냅샷 + SSE 변경분)
├── api/
│   ├── client.mjs        # fetch, 액세스 토큰(JWT) 저장·Bearer 헤더
│   ├── vstock.mjs        # 백엔드 엔드포인트와 응답 변환
│   └── stream.mjs        # SSE(/stream) 구독
├── lib/                  # 표시 형식, 차트 계산, 주문 상태, 주문 목록 재조회 규칙, 관심 종목 (순수 함수, 테스트 대상)
├── components/           # 공통 UI, 캔들 차트, 호가창, 주문 입력, 주문 내역
└── pages/                # 거래소, 내 자산, 투자 대회, 시장 뉴스, 시장 개요, 로그인
```

화면 컴포넌트는 서버 응답을 직접 다루지 않는다. 응답 형태가 바뀌면 `api/vstock.mjs`의 변환 함수만 고친다.

## 백엔드 연동

같은 출처로 호출한다. 개발 중에는 Vite 프록시가, 배포 시에는 같은 서버나 리버스 프록시가 경로를 넘겨야 한다.

| 기능 | 요청 | 비고 |
| --- | --- | --- |
| 회원가입 | `POST /users` `{email, password, name}` | 201. 이미 가입한 이메일 409, 입력 오류 400. 가입 후 같은 이메일·비밀번호로 바로 로그인 |
| 로그인 | `POST /auth/login` `{email, password}` (JSON) → `{accessToken, tokenType, expiresIn, userId, email}` | 실패 401. 토큰은 `localStorage`(`vstock-access-token`)에 만료 시각과 함께 저장해 탭끼리 공유 |
| 내 정보 | `GET /users/me` | 저장된 토큰이 지금 회원의 것인지 확인. 새로고침 후 로그인 복원에 사용 |
| 로그아웃 | 서버 호출 없음 | 이 회원의 토큰만 지운다. 다른 탭이 다른 계정으로 로그인했으면 그 토큰은 남긴다 |
| 종목 | `GET /stocks/{stockId}` → `{stockId, name, sector, currentPrice}` | 종목 식별자는 숫자 `stockId` |
| 장 시간 연장 | `GET /stocks/market-hours`, `PUT /stocks/market-hours` `{extended}` → `{extended, openTime, closeTime}` | 거래소 화면 위쪽 버튼. 시장 전체에 적용되고 로그인한 회원이면 누구나 바꿀 수 있다 |
| 차트 | `GET /stocks/{stockId}/candles?interval=&limit=` | 간격 `1m, 10m, 1h, 1d, 1M`. 화면은 120개 요청(서버 기본 300, 최대 1000) |
| 주문 | `POST /orders` `{stockId, type: BUY\|SELL, quantity, price}` | 결과 확인이 필요하면 같은 요청 본문과 `Idempotency-Key`로 재전송. 201 + 주문. 잔고·보유 부족 409. 주문 가격은 입력을 마치면 입력한 금액 이하의 가장 가까운 호가(10원 단위, `TICK_SIZE`)로 맞추고, +/− 버튼은 한 호가씩 움직인다. 그날 상·하한가(기준가 ±30%, `priceLimits`)를 넘으면 상한가·하한가로 맞춘다. 서버도 같은 규칙으로 검사해 범위 밖이면 400. 주문은 그날만 유효해 남은 수량은 폐장 때 서버가 자동 취소한다(주문 알림으로 반영) |
| 주문 취소 | `DELETE /orders/{orderId}` | 200 + 주문. `CANCELED`만 취소 완료, `PENDING`은 취소 요청 접수 후 확인 중, `COMPLETE`는 이미 체결 완료. 409·503은 서버 메시지 또는 기본 오류 문구 표시 |
| 내 주문 목록 | `GET /users/me/orders?status=&cursor=&size=` → `{orders, nextCursor}` | 미체결 탭은 `status=PENDING&size=100`, 전체 탭은 `size=20`에 커서 '더보기'. `X-Expected-User-Id`를 함께 보낸다 |
| 주문별 체결 | `GET /users/me/orders/{orderId}/trades` → `{orderId, trades}` | 주문 행을 펼치면 시각·가격·수량을 보여 준다 |
| 현재가 | `SSE price:{stockId}` (`/stream?topics=...`) | `{stockId, price, quantity, executedAt}` |
| 봉 | `SSE candles:{stockId}:{interval}` | 같은 `time`의 봉을 교체. REST 응답 `seq` 이하 메시지는 버린다 |

인증이 필요한 요청(주문, 내 주문·체결, 내 정보)에만 `Authorization: Bearer {accessToken}`을 싣는다. 종목·차트·스트림 같은 공개 조회에는 싣지 않는다(만료된 토큰을 보내면 공개 API도 401이 된다). 401을 받거나 만료 시각이 지나면 토큰을 지우고 로그인 화면으로 돌아간다. 다른 탭이 다른 계정으로 로그인하면 기존 탭은 주문을 보내지 않고 다시 로그인을 요청한다.

주문 상태는 `PENDING`(미체결·부분 체결) · `COMPLETE`(체결 완료) · `CANCELED`(취소) · `REJECTED`(주문 거부)로 표시한다. 전일 종가와 당일 고가·저가·거래량은 일봉(`interval=1d&limit=2`)에서 KST 기준으로 계산하고, 현재가 메시지로 갱신한다. 스트림이 다시 연결되면 종목과 차트를 REST로 다시 받는다.

주문 목록은 서버에서 받는다. 주문·취소 직후 한 번, 미체결 주문이 있는 동안에는 그 종목의 현재가 메시지(체결 신호)를 받을 때마다 다시 조회한다. 미체결이 없어도 같은 회원이 다른 기기에서 낸 주문을 보이게 하려고 탭이 보이는 동안 10초마다 다시 조회한다. 재조회는 최소 2초 간격이고 진행 중인 요청과 합치며, 탭이 숨겨진 동안은 멈췄다가 탭에 돌아오면 바로 받는다. 각 주문 행에는 잔량(`remainingQuantity`)을 함께 표시한다. 취소 확인창은 서버의 `remainingQuantity`를 쓰고, `cancelable=false`인 주문은 취소 버튼을 비활성화한다. 서버가 목록 API에 404를 주면 '준비 중'을 표시하고, 이 화면에서 받은 주문·취소 응답만 보여 준다.

조회 요청도 주문과 같이 세션 확인 토큰의 회원과 화면의 회원이 같은지 확인하고, 응답이 온 사이 다른 탭에서 계정이 바뀌면 응답을 버린다. 다른 탭에서 로그인하거나 로그아웃하면 기존 화면을 로그인 화면으로 돌린다. 주문 생성과 취소의 `X-Expected-User-Id`는 서버가 인증된 회원과 비교하는 값이다. 주문의 소유자는 서버가 인증 정보로 결정한다. 서버가 `409 USER_MISMATCH`를 반환하면 다시 로그인해야 한다.

실거래소 화면에는 위 회원 확인 및 주문 헤더 계약을 지원하는 백엔드가 필요하다. 응답이 끊긴 주문은 탭의 세션 저장소에 남은 같은 요청 본문과 멱등 키로 다시 보낼 수 있다. 앞선 요청이 접수되지 않았다면 재전송 시 접수될 수 있다.

## 배포 (Vercel)

Vercel이 `main`에서 `frontend/`를 빌드해 배포한다. 화면은 API를 같은 출처의 상대 경로(`/auth`, `/competitions`, `/events`, `/orders`, `/stocks`, `/users`, `/stream`)로 부르므로, `vercel.json`의 rewrites가 이 경로를 운영 백엔드(`http://34.64.200.89`)로 넘긴다. 개발 서버의 Vite 프록시와 같은 역할이다. 백엔드는 HTTP만 열려 있어 HTTPS 페이지에서 직접 부르면 브라우저가 막기 때문에 rewrites를 거친다. 백엔드 주소가 바뀌면 이 파일을 함께 바꾼다.

## 화면별 API

| 화면 | 요청 | 비고 |
| --- | --- | --- |
| 종목 선택·현재가 | `GET /stocks`, `price:{id}` 스트림 | 종목 코드(`symbol`)와 기준가(`basePrice`, 등락률의 기준)를 함께 받는다 |
| 호가창 | `GET /stocks/{id}/orderbook`, `orderbook:{id}` 스트림 | 구독을 먼저 걸고 스냅샷을 받는다. 스냅샷보다 먼저 온 스트림 값이 있으면 그쪽을 쓴다 |
| 기업 소개 | `GET /stocks/{id}/profile` | 모달을 열 때 받는다 |
| 주문 패널·내 자산 | `GET /users/me/account`, `GET /users/me/stocks` | 주문 가능 금액·예약금·매도 가능 수량. 주문·주문 알림 때와 30초마다 다시 받고, 평가액·손익은 실시간 현재가로 화면에서 다시 계산한다 |
| 자산 추이 | `GET /users/me/equity-history?days=30` | 폐장한 날의 기록에 오늘 실시간 총자산을 이어 그린다 |
| 주문 알림 | `POST /users/me/stream-tickets` → `GET /stream?ticket=` | 아래 참고 |
| 투자 대회 | `GET /competitions`, `GET /competitions/{id}/leaderboard` | 대회를 바꿀 때마다 순위표를 받는다. 도중에 가입한 회원도 나누지 않고 한 순위로 보여 준다. 로그인 토큰을 실어 내 순위(`me`)를 함께 받는다 |
| 시장 뉴스 | `GET /events?sector=&page=`, `GET /events/{id}` | 최근 공개 순 20개씩 받고 "뉴스 더 보기"로 다음 페이지를 붙인다. 섹터(금융·IT·의료)를 고르면 그 섹터 뉴스만 받는다(시장 전체 뉴스는 전체에만 나온다). 뉴스를 누르면 상세를 받아 본문을 보여 준다 |
| 차트 뉴스 표시 | `GET /events?from=&size=100` | 차트 첫 봉 이후 공개된 뉴스 중 그 종목 섹터와 시장 전체 뉴스를 5분마다 받는다. 공개 시각이 속한 봉 위에 표시하고(그 시간에 체결이 없으면 다음 봉), 같은 봉의 뉴스는 개수로 묶는다. 봉에 마우스를 올리면 툴팁에 제목이, 표시를 누르면 상세 창이 열린다. 실패해도 차트는 그대로 보인다 |

### 주문 알림 스트림

`EventSource`는 토큰 헤더를 못 붙여서 연결할 때마다 30초짜리 일회용 티켓을 받아 `/stream?ticket=`으로 연결한다(시세 스트림과 별도 연결). 이벤트 `orders:{userId}`의 데이터는 주문 목록 항목과 같아 받은 주문을 목록에 바로 반영한다. 아직 받지 않은 오래된 페이지의 주문은 넣지 않는다. 티켓이 일회용이라 브라우저 자동 재연결은 실패하므로, 끊기면 바로 닫고 새 티켓으로 다시 연결한다(3초부터 최대 30초까지 늘려 가며). 연결될 때마다 주문 목록과 계좌를 다시 받아 끊긴 동안의 변경을 맞춘다. 티켓 요청이 401이면 로그인 화면으로 돌아간다.

알림이 연결된 동안은 위의 주문 목록 재조회(현재가 신호·10초 간격)를 멈추고, 끊긴 동안만 재조회로 버틴다.

## 상단 알림

상단 바의 종 버튼. 뉴스가 공개되거나 내 주문이 체결되면 빨간 표시와 개수가 뜬다.

- 위 주문 알림 스트림 연결로 `notifications:{userId}` 이벤트를 받아 맨 위에 더한다(최대 20개, 같은 알림은 한 번만).
- 연결될 때마다 `GET /users/me/notifications`로 최근 20개와 남은 수를 다시 받는다(끊긴 동안 온 알림 포함).
- 누르면 최근 20개를 요약해 보여 주고, 닫으면(버튼·바깥·Esc·항목 클릭) 펼쳐 본 알림 중 가장 큰 ID까지 `DELETE /users/me/notifications?upTo=`로 지운다. 펼친 사이에 온 알림은 본 것으로 치고, 닫은 뒤에 온 알림은 남는다.
- 뉴스 알림은 시장 뉴스(`#news`), 체결 알림은 거래소(`#exchange`)로 이동한다.

## 관심 종목

서버에 저장하지 않고 이 브라우저의 `localStorage`에 회원별로 둔다(`vstock-favorites:{userId}`, 값은 종목 ID 배열). 같은 브라우저에서 다른 계정으로 로그인해도 목록이 섞이지 않고, 다른 기기에서는 보이지 않는다. 회원별 값이 없으면 예전 키(`vstock-favorites`)의 목록을 이어받는다. 다른 탭에서 바꾸면 `storage` 이벤트로 바로 반영하고, 저장에 실패하면(사생활 보호 모드 등) 이번 화면에서만 유지한다. 규칙은 `lib/favorites.mjs`(순수 함수, 테스트 대상), 화면 상태는 `useFavorites`다.

## 아직 지원하지 않는 기능

모든 화면이 서버 API를 쓴다. 주문 목록 API가 `404`를 주는 서버(이전 버전)에서는 이 화면에서 접수·취소한 주문만 보여 주고 그렇다는 안내를 띄운다. 주문은 지정가만 지원한다(시장가 없음). 오류 응답 본문에 `message`가 없어(Spring 기본 설정) 상태 코드별 문구로 대신 표시한다.

## 발표용 화면

`?presentation=1`(거래소), `?presentation=market-overview`, `?presentation=competitions`는 `presentation.mjs`의 가상 데이터로만 그린다. 서버와 연결하지 않으며 상단에 "발표용 · 가상 데이터" 표시가 붙고 주문 버튼은 동작하지 않는다. 로그인 화면의 "발표용 화면 보기"로도 들어갈 수 있다.
