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
| `VITE_API_TARGET` | `http://localhost:8080` | 개발 서버가 `/auth`, `/orders`, `/stocks`, `/users`, `/stream`을 넘길 백엔드 주소 |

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
│   ├── stream.mjs        # SSE(/stream) 구독
│   └── pending-apis.mjs  # 아직 없는 API 목록 (화면의 준비 상태 표시에 사용)
├── lib/                  # 표시 형식, 차트 계산, 주문 상태, 주문 목록 재조회 규칙 (순수 함수, 테스트 대상)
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
| 차트 | `GET /stocks/{stockId}/candles?interval=&limit=` | 간격 `1m, 10m, 1h, 1d, 1M`. 화면은 120개 요청(서버 기본 300, 최대 1000) |
| 주문 | `POST /orders` `{stockId, type: BUY\|SELL, quantity, price}` | 결과 확인이 필요하면 같은 요청 본문과 `Idempotency-Key`로 재전송. 201 + 주문. 잔고·보유 부족 409 |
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

## 아직 없는 API (화면에 준비 상태로 표시)

| 요청 | 쓰는 곳 |
| --- | --- |
| `POST /auth/signup` | 회원가입 탭 |
| `GET /stocks` | 종목 목록. 지금은 `/stocks/1`부터 404가 나올 때까지 조회한다 |
| `GET /users/me/account`, `GET /users/me/stocks` | 주문 가능 금액·예약금·보유 종목·평가손익 (내 자산, 주문 패널) |
| `SUB /user/queue/orders` | 내 주문 체결·취소 알림. 지금은 현재가 메시지를 신호로 주문 목록을 다시 조회한다 |
| `orderbook:{id}` 토픽 발행 데이터 | 호가창. 경로는 있으나 발행 코드와 payload 형식이 없다 |
| `GET /users/me/equity-history` | 일별 자산 기록 |
| `GET /competitions` | 투자 대회와 순위 |
| `GET /news`, `GET /stocks/{id}/profile` | 시장 뉴스, 기업 소개 |

그 밖에 시장가 주문은 서버가 지원하지 않아 비활성화했다. 오류 응답 본문에 `message`가 없어(Spring 기본 설정) 상태 코드별 문구로 대신 표시한다.

## 발표용 화면

`?presentation=1`(거래소), `?presentation=market-overview`, `?presentation=competitions`는 `presentation.mjs`의 가상 데이터로만 그린다. 서버와 연결하지 않으며 상단에 "발표용 · 가상 데이터" 표시가 붙고 주문 버튼은 동작하지 않는다. 로그인 화면의 "발표용 화면 보기"로도 들어갈 수 있다.
