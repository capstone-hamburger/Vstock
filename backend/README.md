# Vstock Backend

Vstock API 서버. Spring Boot + JPA + MySQL.

공통 컨벤션은 루트 [README.md](../README.md), 코드 컨벤션은 [CONTRIBUTING.md](CONTRIBUTING.md)를 참고한다.

---

## 기술 스택

| 항목 | 버전 |
| --- | --- |
| Java | 21 |
| Spring Boot | 4.1.2 |
| Gradle | 9.8.2 (wrapper) |
| MySQL | 8.0 (Docker) |

---

## 로컬 실행

아래 명령은 모두 **`backend/` 디렉터리에서** 실행한다. `docker-compose.yml`과 Spring의 `.env` 조회 경로가 모두 이 디렉터리를 기준으로 동작한다.

### 1. 환경변수 파일 생성

```bash
cd backend
cp .env.example .env
```

`.env`를 열어 값을 채운다.

```properties
MYSQL_PORT=3306
MYSQL_DATABASE=vstock
MYSQL_USER=vstock
MYSQL_PASSWORD=비밀번호
MYSQL_ROOT_PASSWORD=루트비밀번호

DB_URL=jdbc:mysql://localhost:3306/vstock?serverTimezone=Asia/Seoul&characterEncoding=UTF-8
DB_USERNAME=vstock
DB_PASSWORD=비밀번호
```

`.env`는 `.gitignore`에 등록되어 있다. 커밋하지 않는다.

### 2. MySQL 컨테이너 기동

```bash
docker compose up -d
```

중지는 `docker compose down`, 데이터까지 삭제하려면 `docker compose down -v`.

### 3. 애플리케이션 실행

```bash
./gradlew bootRun
```

`local` 프로필이 기본 활성화되며, `LocalDataInitializer`가 시드 데이터를 넣는다.

### 4. 테스트

```bash
./gradlew test
```

대부분의 테스트는 위 MySQL 컨테이너가 떠 있어야 한다 (`@AutoConfigureTestDatabase(replace = NONE)`). 소켓 테스트만 예외로 DB 없이 돌아간다.

```bash
./gradlew test --tests "com.example.vstock.global.websocket.*"
```

---

## WebSocket

종목 상세 화면은 **진입 시 REST로 스냅샷을 받고, 이후 소켓으로 변경분만 받는다.**

| 항목 | 값 |
| --- | --- |
| 핸드셰이크 | `ws://localhost:8080/ws` (STOMP) |
| 구독 prefix | `/topic` |
| 발행 prefix | `/app` (클라이언트 → 서버) |
| 체결가 경로 | `/topic/stocks/{stockId}/price` |
| 호가 경로 | `/topic/stocks/{stockId}/orderbook` |
| 봉 경로 | `/topic/stocks/{stockId}/candles/{interval}` (`1m`, `10m`, `1h`, `1d`, `1M`) |
| 종목 스냅샷 | `GET /stocks/{stockId}` (진입 시 1회) |

종목 스냅샷 응답과 체결가 푸시 형식은 다음과 같다. 스냅샷의 `currentPrice`는 소켓과 같은 기준(최근 체결가, 체결이 없으면 DB 값)이고, 서버를 재시작한 직후에는 저장된 마지막 1분봉의 종가로 시작한다. 그래서 스냅샷을 받은 뒤 구독해도 값이 어긋나지 않는다.

```json
// GET /stocks/1
{ "stockId": 1, "name": "삼성전자", "sector": "IT", "currentPrice": 70300 }

// /topic/stocks/1/price (체결 1건마다)
{ "stockId": 1, "price": 70300, "quantity": 5, "executedAt": 1793059200000 }
```

`executedAt`은 epoch 밀리초다. 없는 종목은 404.

### 봉 푸시 규칙

봉(`/candles/{interval}`)은 체결 1건이 아니라 **그 봉의 전체 상태**를 보낸다. 클라이언트는 같은 `time`의 봉을 통째로 교체한다.

- **구독한 간격만 보낸다.** 그 경로를 구독하는 연결이 없으면 메시지를 만들지 않는다. 간격을 바꾸면 새 간격을 구독한 뒤 REST로 현재 봉부터 받는다. (구독자 수는 `SubscriptionRegistry`가 센다.)
- **진행 중인 봉(`finalized: false`)은 모아서 보낸다.** 경로별로 최신 상태만 들고 있다가 `vstock.websocket.candle-flush-millis`(기본 100ms)마다 한 번씩 보낸다. 봉은 교체하는 값이라 중간 상태를 건너뛰어도 결과가 같다.
- **마감된 봉(`finalized: true`)은 즉시 보낸다.** 모아 둔 이전 진행 상태는 버린다.
- 체결가(`/price`)는 체결마다 바로 보낸다.

### 구성

```
global/
├── config/
│   └── WebSocketConfig.java            # 엔드포인트·브로커·인터셉터·에러핸들러 등록
├── websocket/
│   ├── WebSocketDestination.java       # 구독·발행 경로 (문자열은 여기서만 만든다)
│   ├── StompAuthChannelInterceptor.java # CONNECT 인증 (#5 전까지 통과) + 클라이언트 SEND를 /app으로 제한
│   ├── StompEventListener.java         # 연결·구독 생명주기 로깅
│   ├── SubscriptionRegistry.java       # 경로별 구독자 수 (구독한 봉만 발행하기 위해)
│   └── WebSocketErrorHandler.java      # STOMP 예외 로깅 후 ERROR 프레임
└── security/                           # Spring Security 설정 (#5에서 구현)

domain/stock/
├── controller/
│   └── StockController.java            # GET /stocks/{stockId}
├── event/
│   └── TradeEvent.java                 # 체결 1건 (체결 엔진 연동부가 발행)
├── service/
│   ├── StockService.java               # 종목 스냅샷 (최근 체결가 우선)
│   ├── LatestPriceStore.java           # 종목별 최근 체결가 (메모리)
│   ├── LatestPriceInitializer.java     # 서버 시작 시 마지막 1분봉 종가로 최근 체결가 복구
│   ├── StockPriceListener.java         # TradeEvent → 현재가 갱신 + /price 푸시
│   └── StockMessagePublisher.java      # 종목 변경분 발행 (봉은 구독 간격만, 진행 봉은 모아서)
└── dto/                                # StockResponse, PriceResponse
```

소켓 **공통 설정은 `global/`**, **도메인별 발행은 `domain/<도메인>/service/`** 에 둔다. 발행할 때는 도메인 publisher를 주입받아 쓰고, 경로 문자열이나 `SimpMessagingTemplate`을 직접 다루지 않는다.

```java
stockMessagePublisher.publishPrice(stockId, payload);
stockMessagePublisher.publishOrderbook(stockId, payload);
```

> 클라이언트가 `/topic/...`로 직접 SEND하면 다른 구독자에게 가짜 시세를 뿌릴 수 있어서, 클라이언트의 SEND는 `/app/...`만 허용하고 나머지는 ERROR 프레임으로 거절한다. 서버가 발행하는 메시지에는 영향이 없다.
>
> `StompAuthChannelInterceptor`는 **아직 인증을 하지 않는다.** 차트·호가창은 공개 구독 대상이고, 주문 세션 인증은 HTTP 주문 경로에 적용된다. 인증이 필요한 구독을 추가하기 전에 반드시 채워야 한다.

### 허용 Origin

소켓 핸드셰이크는 CORS 대상이 아니라 Origin을 따로 허용해야 한다. `application.yml`의 값을 프론트 dev 서버 포트에 맞게 조정한다.

```yaml
vstock:
  websocket:
    allowed-origins: http://localhost:3000,http://localhost:5173
```

### 로컬 확인

앱을 띄운 뒤 브라우저 콘솔에서 확인한다 (허용 Origin에 포함된 페이지에서 실행해야 한다).

```js
const client = new StompJs.Client({ brokerURL: 'ws://localhost:8080/ws' });
client.onConnect = () => {
  client.subscribe('/topic/stocks/1/price', (msg) => console.log(JSON.parse(msg.body)));
};
client.activate();   // 연결

client.deactivate(); // 연결 끊기 (STOMP DISCONNECT 후 소켓 종료, 구독은 서버가 함께 정리한다)
```

종목 화면을 벗어날 때는 `deactivate()`를 호출한다. 탭이 닫히거나 네트워크가 끊겨 DISCONNECT를 못 보내는 경우를 위해 서버는 하트비트(10초)를 켜 두었고, 클라이언트가 하트비트를 협상했다면(`@stomp/stompjs`는 기본 10초) 그 시간 안에 신호가 없는 세션을 끊어서 정리한다.

구독자가 없을 때 발행된 메시지는 예외 없이 버려진다. 놓친 구간은 REST 스냅샷으로 다시 받는 것을 전제한다.

> 현재 브로커는 **인메모리**다. 서버를 여러 대로 늘리면 인스턴스별로 구독이 분리되므로 외부 브로커(Redis/RabbitMQ)로 교체해야 한다.
>
> `TradeEvent`를 실제로 발행하는 지점(체결 엔진 연동)은 후속 이슈 범위다. 그 전까지 `/price`는 이벤트를 직접 발행해야 움직인다.

---

## 체결 보관

엔진이 알려준 체결은 `trades`에 한 건씩 저장한다. 회원이 낀 체결은 기록이라 지우지 않고, **봇끼리의 체결은 서버 재시작 때 저장되지 않은 1분봉을 다시 만드는 재료**라서 `BotTradePurger`가 주기적으로 지운다.

- 종목별 삭제 기준은 **저장된 마지막 1분봉의 끝**과 **현재 시각 - 보관 시간** 중 이른 쪽이다. 서버가 꺼져 있던 동안의 체결과 저장에 실패한 봉의 재료가 지워지지 않게 하려는 것이다.
- 저장된 1분봉이 없는 종목은 지우지 않는다.

| 설정 | 기본값 | 설명 |
| --- | --- | --- |
| `vstock.trade.bot-retention-minutes` | 5 | 봇 체결을 최소한 이만큼 남긴다 (1 이상) |
| `vstock.trade.purge-interval-millis` | 60000 | 정리 주기. 서버 시작 후 한 주기 뒤에 처음 실행한다 |

---

## 패키지 구조

```
com.example.vstock
├── global
│   ├── common      # BaseTimeEntity 등 공통 상위 타입
│   ├── config      # JPA·WebSocket 등 설정
│   ├── websocket   # 소켓 공통 (경로, 인터셉터, 이벤트, 에러 핸들러)
│   └── security    # Spring Security 설정 (#5)
├── domain          # 도메인별 entity / repository / service / controller / dto
│   ├── user
│   ├── bot
│   ├── stock
│   ├── order
│   └── userstock
└── infra           # 외부 시스템 연동 (C 체결 엔진, LLM API 등)
```

상세 규칙은 [CONTRIBUTING.md](CONTRIBUTING.md) 참고.

---

## IntelliJ 설정

모노레포 전환으로 Gradle 프로젝트 루트가 `backend/`로 내려갔다. 기존에 레포 루트로 프로젝트를 열어 뒀다면 `backend/build.gradle`을 Gradle 프로젝트로 다시 import한다.

---

## 주문 API

주문자 ID는 로그인 세션의 `@AuthenticationPrincipal`에서 가져온다. 취소는 로그인 회원이 소유한 주문으로 조회 범위를 제한한다.

### 로그인과 CSRF

1. `GET /auth/csrf`에서 세션 쿠키와 응답 JSON의 `headerName`·`token`을 받는다.
2. 같은 쿠키와 CSRF 헤더를 보내면서 `POST /auth/login`을 호출한다. `email`, `password`는 `application/x-www-form-urlencoded` 본문에 넣는다. 비밀번호는 UTF-8 기준 최대 72바이트다. URL 쿼리나 72바이트 초과 입력은 `400`, 다른 본문 형식은 `415`를 반환한다. 성공은 `204`, 자격 증명 불일치는 `401`이다.
3. 로그인 응답의 새 세션 쿠키를 사용해 `GET /auth/csrf`를 다시 호출한다. 주문 생성·취소와 `POST /auth/logout`에 새 CSRF 토큰을 보낸다. 로그아웃은 `204`를 반환하고 세션을 무효화한다.

`GET /auth/csrf`의 응답에는 `token`, `headerName`, `parameterName`, `userId`, `email`이 있다. 로그인된 세션은 `userId`를 숫자, `email`을 문자열로 받고 비로그인 세션은 두 필드 모두 `null`을 받는다.

로그인 계정은 `users` 테이블에 BCrypt 해시로 준비한다. 기존 평문 비밀번호가 있는 계정은 비밀번호를 재설정해 해시를 저장해야 한다. 회원가입은 별도 작업이다. 브라우저는 같은 출처에서 쿠키를 전달하고, 배포 환경에서는 HTTPS를 사용한다.

로컬 DB에서만 확인할 경우 `htpasswd -nBC 10 vstock-local`을 실행해 테스트 비밀번호의 해시를 만든 뒤, 출력에서 `vstock-local:` 뒤의 해시를 넣는다.

```sql
INSERT INTO users (name, email, password, balance, investment, created_at, updated_at)
VALUES ('로컬 주문 테스트', 'order-local@example.test', '<BCrypt 해시>', 100000, 0, NOW(), NOW());
```

IntelliJ HTTP Client에서는 `backend/http/http-client.private.env.json`에 `local` 환경을 만들고, `orderEmailEncoded`와 `orderPasswordEncoded`에 URL 인코딩한 이메일·비밀번호를 넣는다. CSRF 조회 → 로그인 → 로그인 후 CSRF 조회 순서로 실행한다. 로그인에 사용한 세션 쿠키는 HTTP Client가 이어서 보낸다.

### 매수·매도 요청

`POST /orders`

```json
{
  "stockId": 1,
  "type": "BUY",
  "quantity": 10,
  "price": 10000
}
```

- `type`은 `BUY`(매수) 또는 `SELL`(매도)이다. 현재는 지정가 주문만 지원한다.
- 종목 ID·수량·가격은 양의 정수이며 주문 금액은 `long` 범위 이내여야 한다.
- 성공하면 `201 Created`와 주문을 반환한다. 엔진을 켜면 엔진 결과까지 반영된 상태(`PENDING`·부분체결·`COMPLETE`)이고, `vstock.engine.request-timeout` 안에 결과가 오지 않으면 `PENDING`으로 응답한 뒤 도착하는 대로 반영한다.
- 가격은 엔진 범위(1 ~ 2,147,483,647) 안이어야 한다.
- 엔진에 연결되지 않았으면 주문을 저장하지 않고 `503`을 반환한다.
- 매수는 모든 종목의 미체결 매수 예약금을 잔고에서 제외하고 검사한다.
- 매도는 해당 종목의 미체결 매도 예약 수량을 보유 수량에서 제외하고 검사한다.
- 같은 회원의 주문 생성·취소는 회원 행 잠금과 하나의 트랜잭션으로 처리한다.
- `Idempotency-Key`는 선택이다. 한 주문 시도에 키 하나를 발급하고 응답을 받지 못했을 때 같은 키를 사용한다. 키는 대소문자를 구분하며 영문자, 숫자, `.`, `_`, `~`, `-`로 된 1~128자다. 회원별로 첫 주문 결과의 HTTP 상태와 본문을 저장하며, 이후 같은 키로 보낸 요청에는 현재 체결·취소 상태나 새 요청 본문과 관계없이 저장된 결과를 반환한다. 주문 단계에서 확정한 오류 응답은 `{"message":"..."}` 형식이다. 인증·CSRF·회원 헤더·본문 검증은 요청마다 적용한다.
- 주문 생성·취소에 `X-Expected-User-Id`를 선택으로 보낼 수 있다. 주문을 시작할 때 확인한 회원 ID를 10진 문자열로 보낸다. 현재 세션 회원과 다르면 `409 Conflict` 및 `{"code":"USER_MISMATCH"}`를 반환하고 주문을 변경하지 않는다. 주문의 소유자는 세션에서 확인한다.

### 매수·매도 취소

`DELETE /orders/{orderId}`

- 성공하면 `200 OK`와 `CANCELED` 주문을 반환한다. 주문 행은 삭제하지 않는다. 엔진 관리 주문은 엔진의 취소 결과로 확정하며, 그 사이 이미 체결된 수량은 유지한다. 엔진 응답이 늦으면 `PENDING`으로 응답하고 결과가 오면 확정한다.
- `engineSyncStatus`가 `null`인 주문은 엔진 설정과 관계없이 DB에서 취소한다. 그 외 주문은 엔진이 꺼져 있거나 해당 종목이 준비되지 않았으면 예약을 유지하고 `503`을 반환한다.
- 엔진 연결이 준비됐어도 엔진 접수·취소 결과를 기다리는 주문은 `409`를 반환한다.
- 로그인한 회원이 소유한 대기 주문만 취소할 수 있다. 다른 회원·봇의 주문은 없는 주문과 동일하게 `404`를 반환한다.
- 일부 체결된 주문은 기존 `filledQuantity`를 유지하고 미체결 잔량의 예약만 해제한다.
- 체결 완료·이미 취소된 주문은 `409 Conflict`를 반환한다.

주문 접수·취소는 실제 잔고와 보유 수량을 증감하지 않는다. 예약은 `PENDING` 주문의 `quantity - filledQuantity`로 계산한다. 실제 잔고·보유 수량·체결 수량은 엔진 체결이 정산될 때 바뀐다([체결 엔진 연동](#체결-엔진-연동)).

### 현재가 조회

`GET /stocks/{stockId}`는 [종목 스냅샷](#websocket)을 사용한다. 주문 접수·취소는 시세를 바꾸지 않는다.

### 주문 응답과 확인 방법

- 잘못된 입력: `400 Bad Request`
- 로그인 세션 없음 또는 로그인 자격 증명 오류: `401 Unauthorized` (유효한 CSRF 헤더를 보낸 요청)
- CSRF 헤더 누락 또는 불일치: `403 Forbidden`
- 없는 회원·종목·주문 또는 로그인 회원이 소유하지 않은 주문: `404 Not Found`
- 잔고·보유 수량 부족 또는 취소 불가능한 상태: `409 Conflict`
- 체결 엔진에 연결되지 않음: `503 Service Unavailable`
- IntelliJ HTTP Client 예시는 `http/orders.http`에 있다. DB에 존재하는 종목 ID를 지정한다. 매도하려면 로그인 회원의 보유 주식도 필요하다.

---

## 체결 엔진 연동

엔진은 별도 저장소 [stock-matching-engine](https://github.com/capstone-hamburger/stock-matching-engine)의 C++ 서버다. 계약은 그 저장소의 `docs/backend-json-api.md`(develop `ad4a54f` 기준)를 따른다. 연결 코드는 `infra/engine`, 정산은 `domain/order/service`에 있다.

### 실행

```bash
# 엔진 저장소에서 (Boost, nlohmann-json 필요)
cmake --preset dev && cmake --build --preset dev
./build/dev/app/matching_engine_server 127.0.0.1 9002 1   # 주소, 포트, DB 종목 ID
```

```properties
# backend/.env
VSTOCK_ENGINE_ENABLED=true
VSTOCK_ENGINE_URL=ws://127.0.0.1:9002/
```

엔진 서버 하나가 한 종목을 맡는다. 종목을 늘리면 `vstock.engine.endpoints`에 `"[종목ID]": ws://...`를 추가하고 엔진도 그 종목 ID로 하나 더 띄운다. `enabled=false`(기본값)면 주문은 기존처럼 DB에만 저장된다.

### 대응 관계

| 엔진 필드 | 백엔드 값 |
| --- | --- |
| `orderId` | `orders.order_id` |
| `stockId` | `stocks.stock_id` (엔진 실행 인자와 같아야 한다) |
| `type` | `orders.type` (`BUY`/`SELL`) |
| `userId` | 회원 `users.user_id`, 봇 `1,000,000,000,000,000,000 + bots.bot_id` (`EngineTraderId`) |
| `price` / `quantity` | `orders.price` / 신규는 `orders.quantity`, 재접수는 잔량 |
| `trades[].executedAt` | UTC epoch 밀리초 → `Instant` → `trades.executed_at`(Asia/Seoul) |
| (세션) | 연결마다 새로 만드는 UUID → `trades.engine_session_id` |

### 처리 흐름

1. 주문 트랜잭션: 회원 잠금 → 예약 검사 → `PENDING`, `engineSyncStatus=QUEUED`로 저장·커밋
2. 종목별 전송 잠금에서 주문 상태를 확인하고, `SUBMITTING`으로 커밋한 뒤 엔진으로 보낸다. 복구에서 이미 보낸 주문은 최초 요청이 다시 보내지 않는다. 연결 하나에서 보낸 순서대로 응답이 오므로 대기열 순서로 응답을 대응시킨다(`ERROR`에는 주문 ID가 없다).
3. 응답 원문을 `engine_results`(수신함)에 별도 트랜잭션으로 저장
4. 정산 트랜잭션 하나: 수신함 행 잠금 → 회원(ID 오름차순) → 주문(ID 오름차순) 잠금 → 체결마다 `trades` 저장, 양쪽 `filledQuantity`·상태, 회원 잔고·보유 주식 갱신, `TradeEvent` 발행 → 수신함 `processed=true`
5. 커밋 뒤 `TradeEvent`가 현재가·봉·`/topic/stocks/{id}/price`로 이어진다(`trades[]` 순서대로).

- 부분체결은 `PENDING` + `filledQuantity > 0`, 부분체결 후 취소는 `CANCELED` + `filledQuantity > 0`이다. 엔진 거절이나 미전송 주문은 `REJECTED`(예약 없음)다.
- 매수 체결은 체결가로 잔고를 차감하고 평균 매입단가를 가중 평균으로 다시 계산한다. 지정가와의 차액은 예약에서 풀린다. 매도 체결은 잔고를 늘리고 보유 수량을 줄인다(0이면 행 삭제).
- 봇은 무제한 자금 모델이라 잔고·보유 주식을 바꾸지 않고 주문 체결 수량만 반영한다.
- 같은 응답을 다시 처리해도 수신함 `processed`와 `(engine_session_id, engine_trade_id)` 고유 제약 때문에 정산·시세는 한 번만 반영된다.

### 장애와 복구

| 상황 | 처리 |
| --- | --- |
| 연결 없음(전송 전) | 주문 저장 전 `503`. 준비 확인 뒤 끊긴 경우 엔진이 받지 않았으므로 `REJECTED`로 예약 해제 |
| 정산 트랜잭션 실패(커밋 실패 등) | 선두 응답부터 5초마다 재처리한다. 최초 시도 포함 20회 실패하면 해당 종목을 `RECOVERING`으로 전환하고 신규 주문과 엔진 주문 취소에 `503`을 반환한다. 이후 30초 간격으로 재정산을 시도하고 대조에 성공하면 자동 재개한다. |
| 전송 후 응답 유실·지연 | 응답이 `stale-timeout`을 넘으면 연결을 끊는다. 재연결 때 저장된 응답을 먼저 정산하고, `SUBMITTING`·`CANCELING`·`REPLAYING`으로 남은 요청은 `RECONCILE_REQUIRED`로 표시한다. |
| `ERROR/INTERNAL_ERROR`, 취소 수량 불일치 또는 취소 결과 불명 | `RECONCILE_REQUIRED`로 표시하고 예약을 유지한다. `ORDER_NOT_FOUND`와 `ALREADY_CANCELED`만으로는 직전에 체결된 수량을 확인할 수 없다. |
| 서버·엔진 재시작, 재연결 | 현재가 조회로 선행 응답 수신 확인 → 수신함 순서대로 정산 → 미확정 주문 검사 → 현재가와 호가 대조. 새 연결에서 현재가가 `null`이고 양쪽 호가가 모두 비었을 때만 `SYNCED` 잔량을 재적재한다. 중복 ID는 수동 확인 대상으로 남긴다. `QUEUED` 최초 전송이나 재적재 후에는 다시 대조한다. |

#### 데모 중 종목 복구 (종목 ID 1 기준)

1. 백엔드 로그에서 `stockId`, `engineResultId`, 보류 사유를 확인한다. DB 연결 등 정산 실패 원인을 해결하고 다음 자동 재시도를 기다린다.
2. `RECONCILE_REQUIRED` 또는 현재가·잔량 불일치가 나오면 엔진 기록과 `engine_results`, `orders`, `trades`에서 양쪽 주문의 체결·취소, 예약과 실제 잔고·보유 수량을 대조한다. 증거가 없으면 차단을 유지한다. 상태만 바꾸거나 수신함을 지우지 않는다.
3. 원인을 해결한 뒤 즉시 재시도하려면 기존 백엔드를 정상 종료하고 같은 설정으로 `backend/`에서 `./gradlew bootRun --args='--vstock.engine.recovery-stock-id=1'`을 실행한다. 기존 실행 명령에 같은 인자를 추가해도 된다. 해당 종목의 첫 연결에서 한 번만 30초 대기를 건너뛴다. 검증은 그대로 수행하며 외부 관리 API는 없다.
4. 로그에 `엔진 복구 완료, 주문 접수 시작 stockId=1`이 찍히면 주문을 재개한다. 보류 로그가 남으면 사유에 따라 1~2단계로 돌아간다.

종목당 한 백엔드만 엔진에 주문을 보낸다. 엔진 현재가는 정산된 마지막 수신함 체결가와 대조한다. 엔진 시작 후 첫 체결 전에는 현재가가 `null`이다. 호가 구독은 기본 5초마다 매수·매도 각각 상위 5개 가격대의 합산 잔량만 제공한다. 주문별 잔량이나 유실된 체결은 확인할 수 없으므로 호가가 같아도 `RECONCILE_REQUIRED`를 자동으로 해제하지 않는다.

### 테스트

- `OrderEngineIntegrationTest`: 테스트용 엔진(`FakeMatchingEngine`, 엔진 명세를 따르는 메모리 구현)으로 체결·부분체결·취소·경합·중복 응답·연결 실패·응답 유실·엔진 재시작·정산 실패 재처리를 확인한다.
- `RealEngineIntegrationTest`: 실제 엔진 바이너리를 띄워 주문부터 정산, STOMP 시세·봉 푸시, 엔진 재시작 복구까지 확인한다. 바이너리 경로가 있을 때만 실행한다.

```bash
VSTOCK_ENGINE_BINARY=<엔진 저장소>/build/dev/app/matching_engine_server ./gradlew test
```
