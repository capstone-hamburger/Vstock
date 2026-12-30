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

# JWT 서명 키. 32바이트 이상 임의 문자열 (예: openssl rand -base64 48). 없으면 앱이 기동하지 않는다
JWT_SECRET=서명키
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

`spring.jpa.hibernate.ddl-auto`는 `create`다. **기동할 때마다 테이블을 지우고 다시 만든 뒤** 시드(종목 1개, 봇 6개, 봇 보유 주식 100,000주)를 넣는다. 개발 DB에 남겨야 할 데이터가 있으면 기동 전에 백업한다.

### 4. 테스트

```bash
./gradlew test
```

대부분의 테스트는 위 MySQL 컨테이너가 떠 있어야 한다 (`@AutoConfigureTestDatabase(replace = NONE)`). SSE 스트림 테스트만 예외로 DB 없이 돌아간다.

```bash
./gradlew test --tests "com.example.vstock.global.sse.*"
```

---

## 실시간 스트림 (SSE)

종목 상세 화면은 **진입 시 REST로 스냅샷을 받고, 이후 SSE(Server-Sent Events)로 변경분만 받는다.** 서버에서 클라이언트로만 흐르고, 클라이언트가 보내는 메시지는 없다. 주문은 HTTP(`POST /orders`)로 넣는다.

| 항목 | 값 |
| --- | --- |
| 연결 | `GET /stream?topics=price:1,candles:1:1m` (`text/event-stream`) |
| 체결가 토픽 | `price:{stockId}` |
| 호가 토픽 | `orderbook:{stockId}` |
| 봉 토픽 | `candles:{stockId}:{interval}` (`1m`, `10m`, `1h`, `1d`, `1M`) |
| 종목 스냅샷 | `GET /stocks/{stockId}` (진입 시 1회) |

연결 하나가 토픽 여러 개를 구독한다. 토픽은 연결할 때 정하고, 바꾸려면 새로 연결한다. 이벤트 이름(`event:`)이 토픽 이름이다. 토픽이 1~100개가 아니거나 형식이 틀리면 `400`이다.

종목 스냅샷 응답과 체결가 푸시 형식은 다음과 같다. 스냅샷의 `currentPrice`는 스트림과 같은 기준(최근 체결가, 체결이 없으면 DB 값)이고, 서버를 재시작한 직후에는 저장된 마지막 1분봉의 종가로 시작한다. 그래서 스냅샷을 받은 뒤 구독해도 값이 어긋나지 않는다.

```json
// GET /stocks/1
{ "stockId": 1, "name": "삼성전자", "sector": "IT", "currentPrice": 70300 }
```

```
// GET /stream?topics=price:1 (체결 1건마다)
event: price:1
data: {"stockId":1,"price":70300,"quantity":5,"executedAt":1793059200000}
```

`executedAt`은 epoch 밀리초다. 없는 종목은 404.

### 봉 푸시 규칙

봉(`candles:{stockId}:{interval}`)은 체결 1건이 아니라 **그 봉의 전체 상태**를 보낸다. 클라이언트는 같은 `time`의 봉을 통째로 교체한다. 봉의 집계와 DB 저장은 구독자와 무관하게 항상 일어나고, 아래 규칙은 푸시에만 적용된다.

- **구독한 간격만 보낸다.** 그 토픽을 구독하는 연결이 없으면 메시지를 만들지 않는다. 간격을 바꾸면 새 간격으로 다시 연결한 뒤 REST로 현재 봉부터 받는다. (구독자 수는 `SseHub`가 센다.)
- **진행 중인 봉(`finalized: false`)은 모아서 보낸다.** 토픽별로 최신 상태만 들고 있다가 `vstock.stream.candle-flush-millis`(기본 100ms)마다 한 번씩 보낸다. 봉은 교체하는 값이라 중간 상태를 건너뛰어도 결과가 같다.
- **마감된 봉(`finalized: true`)은 즉시 보낸다.** 모아 둔 이전 진행 상태는 버린다.
- 체결가(`price`)는 체결마다 바로 보낸다.

### 구성

```
global/sse/
├── StreamController.java   # GET /stream — 토픽 검증 후 연결을 SseHub에 등록
├── SseHub.java             # 연결·토픽별 구독자 수 관리, 이벤트 전송, 15초 하트비트
└── StreamTopic.java        # 토픽 이름 (문자열은 여기서만 만든다) + 요청 토픽 검증

domain/stock/
├── controller/
│   └── StockController.java            # GET /stocks/{stockId}, 차트 조회
├── event/
│   └── TradeEvent.java                 # 체결 1건 (체결 엔진 연동부가 발행)
├── service/
│   ├── StockService.java               # 종목 스냅샷 (최근 체결가 우선)
│   ├── LatestPriceStore.java           # 종목별 최근 체결가 (메모리)
│   ├── LatestPriceInitializer.java     # 서버 시작 시 마지막 1분봉 종가로 최근 체결가 복구
│   ├── StockPriceListener.java         # TradeEvent → 현재가 갱신 + price 푸시
│   └── StockMessagePublisher.java      # 종목 변경분 발행 (봉은 구독 간격만, 진행 봉은 모아서)
└── dto/                                # StockResponse, PriceResponse
```

**공통 SSE 설정은 `global/sse`**, **도메인별 발행은 `domain/<도메인>/service/`** 에 둔다. 발행할 때는 도메인 publisher를 주입받아 쓰고, 토픽 문자열이나 `SseHub`를 직접 다루지 않는다.

```java
stockMessagePublisher.publishPrice(stockId, payload);
stockMessagePublisher.publishOrderbook(stockId, payload);
```

> 이 스트림에는 클라이언트가 보내는 경로가 없어서, 가짜 시세를 다른 구독자에게 뿌릴 수 없다. 별도의 STOMP 설정이나 인터셉터도 없다.
>
> 스트림은 **아직 인증을 하지 않는다.** 차트·호가창은 공개 구독 대상이고, JWT 인증은 HTTP 주문 경로에 적용된다. 내 주문 알림 같은 개인 스트림을 추가할 때는 `/stream`과 별도 경로에 JWT 인증을 건다. 브라우저 `EventSource`는 `Authorization` 헤더를 붙일 수 없으므로 fetch 기반 SSE 클라이언트를 쓰거나 스트림 전용 단기 토큰을 발급한다.

### 연결 유지와 정리

- 서버는 15초마다 주석 줄(`:keepalive`)을 보낸다. 프록시가 유휴 연결을 끊지 않게 하고, 탭이 닫히거나 네트워크가 끊긴 연결을 쓰기 실패로 감지해 구독자에서 지운다.
- 연결 직후 `retry:3000`과 `:connected`를 보낸다. 브라우저(`EventSource`)는 끊기면 3초 뒤 스스로 다시 연결한다.
- 프록시·게이트웨이는 응답을 버퍼링하거나 gzip으로 묶지 않게 설정해야 한다. (Vite 개발 프록시는 그대로 동작한다.)

### 로컬 확인

앱을 띄운 뒤 터미널에서 확인한다.

```bash
curl -N 'http://localhost:8080/stream?topics=price:1,candles:1:1m'
```

브라우저 콘솔에서는 다음처럼 확인한다.

```js
const source = new EventSource('/stream?topics=price:1');
source.addEventListener('price:1', (event) => console.log(JSON.parse(event.data)));
source.close(); // 연결 끊기 (서버가 구독을 함께 정리한다)
```

종목 화면을 벗어날 때는 `close()`를 호출한다. 구독자가 없을 때 발행된 메시지는 예외 없이 버려진다. 놓친 구간은 REST 스냅샷으로 다시 받는 것을 전제한다.

> 현재 연결 관리는 **인메모리**다. 서버를 여러 대로 늘리면 인스턴스별로 연결이 분리되므로 외부 브로커(Redis 등)가 필요하다.
>
> 체결 엔진과의 연결(`infra/engine`)은 이 스트림과 별개인 백엔드↔엔진 WebSocket이다.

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
│   ├── config      # JPA 등 설정
│   ├── sse         # 실시간 스트림 공통 (토픽, 연결 관리, /stream 컨트롤러)
│   └── security    # Spring Security 설정 (#5)
├── domain          # 도메인별 entity / repository / service / controller / dto
│   ├── user
│   ├── bot
│   ├── market      # 장 시간 연장 설정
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

## 회원가입·로그인 (JWT)

세션과 CSRF 토큰을 쓰지 않는다. 로그인하면 액세스 토큰(JWT, HS256)을 받고, 인증이 필요한 요청에 `Authorization: Bearer {accessToken}` 헤더로 보낸다.

| API | 인증 | 설명 |
| --- | --- | --- |
| `POST /users` | - | 회원가입. `{"email","password","name"}` → `201` 회원 정보 |
| `GET /users/emails/{email}/availability` | - | 이메일 사용 가능 여부 → `{"available": true}` |
| `POST /auth/login` | - | 로그인. `{"email","password"}` → `200` 토큰 |
| `GET /users/me` | 필요 | 내 정보(이메일, 이름, 잔고, 투자 원금) |

- 회원가입: 이메일 형식·100자 이하, 비밀번호 8자 이상이면서 UTF-8 기준 72바이트 이하(BCrypt 한도), 이름 20자 이하. 위반하면 `400`, 이미 가입한 이메일이면 `409`다. 이메일은 앞뒤 공백을 지우고 소문자로 저장·비교한다. 초기 잔고와 투자 원금은 100만 원이다.
- 로그인 응답: `{"accessToken": "...", "tokenType": "Bearer", "expiresIn": 3600, "userId": 1, "email": "..."}`. 유효 시간은 `vstock.jwt.access-token-validity`(기본 1시간)이다. 이메일·비밀번호 중 무엇이 틀렸는지 구분하지 않고 `401`을 반환한다.
- 토큰이 없거나 만료·위조됐으면 `401`과 `WWW-Authenticate: Bearer` 헤더를 반환한다. 토큰의 회원 ID와 이메일이 지금 DB의 회원과 다르면(DB를 다시 만든 경우 등) 역시 `401`이다.
- 인증이 필요한 경로는 `/orders/**`, `/users/me/**`다. 종목·차트 조회, 실시간 스트림, Swagger는 토큰 없이 호출한다.
- 서버는 토큰을 저장하지 않으므로 로그아웃은 클라이언트가 토큰을 지우는 것으로 처리한다.
- 서명 키는 환경변수 `JWT_SECRET`(32바이트 이상)으로 주입한다. 키를 바꾸면 이미 발급한 토큰은 모두 무효가 된다.
- IntelliJ HTTP Client 예시는 `http/users.http`에 있다. 회원가입 → 로그인 순서로 실행하면 토큰이 전역 변수 `accessToken`에 저장되고, `http/orders.http`가 이 토큰을 사용한다.

## 내 자산 API

로그인한 회원 본인의 자산을 조회한다(`Authorization: Bearer` 필요). 금액은 원, 수익률은 %(소수 둘째 자리 반올림)다. 현재가는 종목 조회 API와 같이 메모리의 최근 체결가를 우선한다.

### 보유 종목 `GET /users/me/stocks`

```json
{"stocks": [{"stockId": 1, "stockName": "브이스톡", "quantity": 10, "reservedQuantity": 3, "availableQuantity": 7,
  "averagePrice": 9000, "currentPrice": 11000, "purchaseAmount": 90000, "valuation": 110000, "profit": 20000, "returnRate": 22.22}]}
```

- 수량이 0인 종목은 빼고 종목 ID 오름차순이다.
- `reservedQuantity`는 미체결 매도 주문의 남은 수량 합계, `availableQuantity`는 지금 매도 주문할 수 있는 수량이다(주문 접수 검사와 같은 기준).
- `returnRate = profit / purchaseAmount × 100`

### 계좌 요약 `GET /users/me/account`

```json
{"balance": 1000000, "reservedCash": 30000, "availableCash": 970000, "stockValuation": 110000,
  "totalAsset": 1110000, "investment": 1000000, "profit": 110000, "returnRate": 11.00}
```

- `balance`: 보유 현금. 매수 금액은 체결될 때 차감되므로 미체결 매수에 묶인 금액도 포함한다.
- `reservedCash`: 미체결 매수 주문의 가격 × 남은 수량 합계, `availableCash = balance - reservedCash`
- `totalAsset = balance + stockValuation`, `profit = totalAsset - investment`, `returnRate = profit / investment × 100` (원금이 0이면 0)

### 일별 자산 기록 `GET /users/me/equity-history?days=30`

```json
{"history": [{"date": "2026-12-27", "balance": 900000, "stockValuation": 150000, "totalAsset": 1050000,
              "investment": 1000000, "profit": 50000, "returnRate": 5.00}]}
```

- 폐장할 때(`MarketSession` → `MarketClosedEvent`) 모든 회원의 그날 자산을 종가로 평가해 `user_asset_snapshots`에 저장한다. 같은 날 다시 폐장하면(장중 재시작 등) 덮어쓴다.
- 최근 `days`일(오늘 포함, 기본 30, 1~365) 기록을 날짜 오름차순으로 준다. 폐장한 날만 있고, 오늘 장중 값은 계좌 요약(`/users/me/account`)으로 본다.
- 가입한 날은 폐장 전까지 기록이 없어 빈 배열이다.

## 투자 대회 API

대회는 달력으로 정해지고 따로 저장하지 않는다. 모든 회원이 자동 참가하고, 순위는 요청 때 회원 자산과 일별 자산 기록(`user_asset_snapshots`)으로 계산한다. 인증 없이 볼 수 있고, Bearer 토큰을 보내면 순위표에 본인 줄(`me`)이 붙는다.

| 주기 | 시작 | ID 예 |
| --- | --- | --- |
| `MONTHLY` (1개월) | 매월 1일 | `MONTHLY-2026-12-01` |
| `QUARTERLY` (3개월) | 1·4·7·10월 1일 | `QUARTERLY-2026-10-01` |
| `HALF_YEARLY` (6개월) | 1·7월 1일 | `HALF_YEARLY-2026-07-01` |
| `YEARLY` (1년) | 1월 1일 | `YEARLY-2026-01-01` |

- `GET /competitions`: 오늘 진행 중인 대회 4개(주기가 짧은 순서). `{competitionId, period, months, label, status, startDate, endDate, participantCount}`
- `GET /competitions/{competitionId}/leaderboard?size=50`: `{competition, entries:[{rank, name, totalAsset, baseAsset, returnRate, tradingDays, me}], me}`. 끝난 대회도 ID로 조회할 수 있다. 형식이 틀리거나 시작 전인 대회는 `404`, `size`는 1~100.

계산 규칙:
- 참가자: 대회가 끝나기 전(마지막 날 포함)에 가입한 모든 회원. 도중에 가입한 회원도 따로 나누지 않고 한 순위로 세운다. 대회가 끝난 뒤 가입한 회원은 참가자가 아니다.
- 기준 자산(`baseAsset`): 시작 전에 가입했으면 시작 직전 거래일의 폐장 총자산, 그 기록이 없으면(서비스 첫 기간) 투자 원금. 도중에 가입했으면 투자 원금(가입 때 자산). 그래서 기존 참가자가 모두 손실이면 방금 가입한 회원(0%)이 1등이다.
- 총자산(`totalAsset`): 진행 중이면 현금 + 보유 주식 × 실시간 현재가, 끝났으면 종료일까지의 마지막 폐장 기록.
- 순위: 수익률 높은 순, 같으면 총자산 큰 순, 같으면 가입 순서. 수익률은 소수 둘째 자리로 반올림해 보여 주지만 순위는 반올림 전 값으로 매긴다.
- 참여 거래일(`tradingDays`): 대회 기간 안의 폐장 기록 수.


주문자 ID는 액세스 토큰으로 인증한 `@AuthenticationPrincipal`에서 가져온다. 취소는 로그인 회원이 소유한 주문으로 조회 범위를 제한한다.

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
- 가격은 호가 단위(`vstock.bot.market.tick-size`, 10원)의 배수이고 그날 가격제한폭(기준가 ±30%, 상한가는 호가로 내림·하한가는 호가로 올림) 안이어야 한다. 아니면 `400`이다. 봇 주문과 같은 규칙이라 범위 밖 체결이 생기지 않는다.
- 주문은 그날만 유효하다(실제 증시의 일반 주문과 같다). 폐장 때 남은 수량은 자동 취소되고 예약금·예약 수량이 풀린다. 폐장 뒤에 넣은 주문은 다음 날 기준가로 검사하므로 다음 날 장이 끝날 때까지 유효하다.
- 엔진에 연결되지 않았으면 주문을 저장하지 않고 `503`을 반환한다.
- 매수는 모든 종목의 미체결 매수 예약금을 잔고에서 제외하고 검사한다.
- 매도는 해당 종목의 미체결 매도 예약 수량을 보유 수량에서 제외하고 검사한다.
- 같은 회원의 주문 생성·취소는 회원 행 잠금과 하나의 트랜잭션으로 처리한다.
- `Idempotency-Key`는 선택이다. 한 주문 시도에 키 하나를 발급하고 응답을 받지 못했을 때 같은 키를 사용한다. 키는 대소문자를 구분하며 영문자, 숫자, `.`, `_`, `~`, `-`로 된 1~128자다. 회원별로 첫 주문 결과의 HTTP 상태와 본문을 저장하며, 이후 같은 키로 보낸 요청에는 현재 체결·취소 상태나 새 요청 본문과 관계없이 저장된 결과를 반환한다. 주문 단계에서 확정한 오류 응답은 `{"message":"..."}` 형식이다. 인증·회원 헤더·본문 검증은 요청마다 적용한다.
- 주문 생성·취소에 `X-Expected-User-Id`를 선택으로 보낼 수 있다. 주문을 시작할 때 확인한 회원 ID를 10진 문자열로 보낸다. 현재 토큰의 회원과 다르면 `409 Conflict` 및 `{"code":"USER_MISMATCH"}`를 반환하고 주문을 변경하지 않는다. 주문의 소유자는 토큰에서 확인한다.

### 매수·매도 취소

`DELETE /orders/{orderId}`

- 성공하면 `200 OK`와 `CANCELED` 주문을 반환한다. 주문 행은 삭제하지 않는다. 엔진 관리 주문은 엔진의 취소 결과로 확정하며, 그 사이 이미 체결된 수량은 유지한다. 엔진 응답이 늦으면 `PENDING`으로 응답하고 결과가 오면 확정한다.
- `engineSyncStatus`가 `null`인 주문은 엔진 설정과 관계없이 DB에서 취소한다. 그 외 주문은 엔진이 꺼져 있거나 해당 종목이 준비되지 않았으면 예약을 유지하고 `503`을 반환한다.
- 엔진 연결이 준비됐어도 엔진 접수·취소 결과를 기다리는 주문은 `409`를 반환한다.
- 로그인한 회원이 소유한 대기 주문만 취소할 수 있다. 다른 회원·봇의 주문은 없는 주문과 동일하게 `404`를 반환한다.
- 일부 체결된 주문은 기존 `filledQuantity`를 유지하고 미체결 잔량의 예약만 해제한다.
- 체결 완료·이미 취소된 주문은 `409 Conflict`를 반환한다.

주문 접수·취소는 실제 잔고와 보유 수량을 증감하지 않는다. 예약은 `PENDING` 주문의 `quantity - filledQuantity`로 계산한다. 실제 잔고·보유 수량·체결 수량은 엔진 체결이 정산될 때 바뀐다([체결 엔진 연동](#체결-엔진-연동)).

### 기업 소개 `GET /stocks/{stockId}/profile`

`{"stockId", "name", "symbol", "sector", "sectorName", "description"}`. `sectorName`은 섹터의 한글 이름, `description`은 소개 문구(정하지 않았으면 `null`)다. 모든 종목은 교육용 가상 기업이다.

### 호가 조회 `GET /stocks/{stockId}/orderbook`

```json
{"stockId": 1, "asks": [{"price": 10010, "quantity": 5}], "bids": [{"price": 9990, "quantity": 10}]}
```

- 회원·봇의 미체결(`PENDING`) 주문의 남은 수량을 가격별로 합친 값이다. 체결 엔진의 호가와 같은 기준이다(엔진 복구 때 이 값으로 엔진 호가를 대조한다).
- `asks`는 낮은 가격부터, `bids`는 높은 가격부터 최대 5단계. 인증은 필요 없고, 없는 종목은 `404`다.
- 실시간 변경은 `/stream?topics=orderbook:{stockId}`로 같은 형태를 받는다. 구독 중인 종목만 `vstock.stream.orderbook-flush-millis`(기본 500ms)마다 다시 계산해 바뀌었을 때만 보낸다. 화면을 열 때는 REST로 먼저 받는다.

### 현재가 조회

`GET /stocks/{stockId}`는 [종목 스냅샷](#실시간-스트림-sse)을 사용한다. 주문 접수·취소는 시세를 바꾸지 않는다.

`GET /stocks`는 전체 종목을 종목 ID 오름차순으로 반환한다: `{"stocks": [{"stockId", "name", "symbol", "sector", "currentPrice", "basePrice"}]}`. 종목 하나의 응답(`GET /stocks/{stockId}`)도 같은 필드다.

- `symbol`: 종목 코드(영문 대문자·숫자 1~10자). 정하지 않은 종목은 `null`이다. local 시드 종목은 `VSTK`.
- `basePrice`(기준가): 장중에는 직전 폐장의 종가(전일 종가)이고 가격제한폭(±30%)의 기준이다. 폐장하면 그날 종가로 바뀐다. 등락률은 `(currentPrice - basePrice) / basePrice`로 계산할 수 있다.

### 주문 응답과 확인 방법

- 잘못된 입력: `400 Bad Request`
- 액세스 토큰 없음·만료·위조: `401 Unauthorized`
- 없는 회원·종목·주문 또는 로그인 회원이 소유하지 않은 주문: `404 Not Found`
- 잔고·보유 수량 부족 또는 취소 불가능한 상태: `409 Conflict`
- 체결 엔진에 연결되지 않음: `503 Service Unavailable`
- IntelliJ HTTP Client 예시는 `http/orders.http`에 있다. DB에 존재하는 종목 ID를 지정한다. 매도하려면 로그인 회원의 보유 주식도 필요하다.

---

### 내 주문 알림 스트림

브라우저 `EventSource`는 `Authorization` 헤더를 붙일 수 없고, 액세스 토큰을 URL에 넣으면 접근 로그에 남는다. 그래서 일회용 티켓으로 연결한다.

1. `POST /users/me/stream-tickets` (Bearer 필요) → `201 {"ticket": "...", "expiresIn": 30}`
2. `GET /stream?ticket=...` → SSE (시세 스트림과 같은 경로, `ticket`이 있으면 주문 알림 연결이고 `topics`는 무시한다). 티켓은 30초 안에 한 번만 쓸 수 있고, 없거나 만료됐거나 이미 썼으면 `401`이다.

- 이벤트 이름은 `orders:{userId}`, 데이터는 주문 목록(`GET /users/me/orders`)의 항목과 같은 형태다. 접수·체결(부분체결 포함)·취소·거절·엔진 동기화로 주문이 바뀔 때마다 온다.
- 변경은 커밋 뒤에 모아 `vstock.stream.order-flush-millis`(기본 200ms)마다 보낸다. 같은 주문이 그 사이 여러 번 바뀌면 마지막 상태만 간다.
- 티켓이 일회용이라 브라우저 자동 재연결은 `401`로 실패한다. 끊기면 연결을 닫고 새 티켓을 받아 다시 연결한 뒤, 놓친 변경은 주문 목록 API로 다시 받는다.
- `topics`로는 `orders:`·`notifications:` 토픽을 구독할 수 없다. 티켓은 서버 메모리에만 있어 서버가 여러 대가 되면 공유 저장소가 필요하다.
- 같은 연결로 내 알림(`notifications:{userId}`)도 온다. 아래 알림 API 참고.

### 알림 API

뉴스가 공개되거나 내 주문이 체결되면 알림을 `notifications` 테이블에 저장하고, 주문 알림 스트림에 `notifications:{userId}` 이벤트로 바로 보낸다.

- 뉴스: 예정된 사건이 공개되면(매분 상태 전이) 모든 회원에게 `{type: NEWS, title: "새 뉴스 · 기술 변화 · IT", message: 뉴스 제목, targetId: eventId}`.
- 체결: 커밋된 체결의 회원 쪽 주문마다 `{type: TRADE, title: "브이스톡 매수 체결", message: "10주 · 10,780원", targetId: 내 orderId, stockId}`. 부분체결도 체결 1건마다 온다. 봇끼리 체결은 알리지 않는다.
- `GET /users/me/notifications` (Bearer) → `{notifications: [{notificationId, type, title, message, targetId, stockId, createdAt}], unreadCount}`. 최근 20개(최신순), `unreadCount`는 남은 전체 수.
- `DELETE /users/me/notifications?upTo={notificationId}` (Bearer) → `204`. 읽은 목록의 가장 큰 ID까지 지운다. 읽는 사이에 온 알림은 남는다. `upTo`가 없으면 모두 지운다.
- 알림을 만들다 실패해도 뉴스 공개와 체결 정산에는 영향이 없다(로그만 남김). 끊긴 동안 온 알림은 다시 연결할 때 목록 API로 받는다.

## 사건·뉴스 API

뉴스는 시장 사건(`events`)을 사용자에게 보여 주는 형태다. 사건은 가격을 직접 바꾸지 않고 봇의 반응값(`event_reaction_params`)만 바꾸며, 가격은 봇 주문이 체결되면서 움직인다. 뉴스 제목·본문은 사건을 만들 때 LLM이 함께 써서 저장한다.

| 메서드 | 경로 | 설명 |
| --- | --- | --- |
| GET | `/events?from=&to=&sector=&page=&size=` | 공개된 사건 타임라인, 최근 공개 순. `from`·`to`는 ISO-8601 날짜·시각(한국 시간), `sector`는 `FINANCE`·`IT`·`MEDICAL`, `size`는 기본 20·최대 100 |
| GET | `/events/{eventId}` | 사건 상세(뉴스 본문 포함). 공개 전(`SCHEDULED`)이거나 없으면 `404` |

```json
// GET /events
{"events": [{"eventId": 1, "category": "POLICY", "title": "정부, 디지털 산업 육성에 5조 원 투입 발표",
             "affectedSector": "IT", "intensity": 3, "publishedAt": "2027-01-01T09:00:00"}],
 "page": 0, "size": 20, "totalCount": 1, "hasNext": false}

// GET /events/1
{"eventId": 1, "dependencyType": "INDEPENDENT", "category": "POLICY", "title": "...", "body": "...",
 "affectedSector": "IT", "intensity": 3, "durationDays": 7, "publishedAt": "2027-01-01T09:00:00", "status": "PUBLISHED"}
```

- `affectedSector`가 `null`이면 시장 전체 사건이다. 목록에는 진행 중(`PUBLISHED`)과 끝난(`EXPIRED`) 사건이 모두 나오고, `SCHEDULED`(아직 일어나지 않은 미래 사건)는 어디에도 나오지 않는다.
- 상태는 `SCHEDULED` → `PUBLISHED`(예정 시각) → `EXPIRED`(예정 시각 + 지속 일수가 지남) 순서로만 바뀐다.

### 사건 생성

| 작업 | 주기 | 처리 |
| --- | --- | --- |
| 연간 일정 (`AnnualEventScheduler`) | 매년 1월 1일 08:30, 기동 직후 1회 | 1년치 사건을 `SCHEDULED`로 저장. 비종속(INDEPENDENT)이 절반 이상이어야 한다. 아직 공개되지 않은 예정 사건이 남아 있으면 만들지 않는다(연말에 기동해 만든 일정과 1월 1일 실행이 겹치지 않게). 일정을 다 공개했으면 다음 기동이나 정기 실행 때 새 1년치를 만든다 |
| 반응값 (`DailyReactionScheduler`) | 매일 08:55 (개장 직전) | 그날 장 시작에 진행 중인 사건마다 페르소나별 민감도(0~2)·반응 지연(0~240분)을 쌓는다. 그날 값이 있으면 만들지 않는다 |
| 상태 전이 (`DailyReactionScheduler`) | 매분 | 예정 시각이 된 사건 공개, 끝난 사건 종료 |

- 연간 일정의 사건은 그날 장 시작 시각(09:00)에 공개되도록 맞춘다. 장중에 공개되는 사건(시각을 따로 정한 경우)도 공개되는 즉시 봇 값에 반영된다(아래 장중 뉴스 재계산).
- LLM 호출은 트랜잭션 밖에서 하고, 검증(`EventLlmResponseValidator`)을 통과한 값만 저장한다. 형식 오류면 한 번 더 부르고, 그래도 실패하면 저장하지 않아 직전 값이 유지된다. 범위를 벗어난 값은 경계값으로, 직전 값 대비 민감도 0.3·지연 60분을 넘는 변화는 그만큼으로 보정한다. 시도마다 `llm_call_logs`에 응답과 검증 결과를 남긴다.
- 봇은 `EventReactionProvider.findActiveReactions(persona, at)`로 그 시각에 공개 중인 사건과 반응값을 읽는다(예정 시각이 지나지 않은 사건은 넣지 않는다). 반응값이 아직 없으면(08:55 이후 장중에 공개된 사건 등) 민감도 1.0, 지연 0분이다.
- 사건은 가격을 직접 바꾸지 않는다. 개장 때 Gemini가 봇 값을 정할 때(`GeminiBotParameterProvider`) 그 종목 섹터와 시장 전체 사건의 제목·강도·페르소나별 반응 강도를 프롬프트에 넣어, 호재·악재 판단이 봇의 주문 확률에 반영된다. `GEMINI_API_KEY`가 없으면 설정값을 쓰므로 사건도 반영되지 않는다.

| 설정 | 환경변수 | 기본값 | 설명 |
| --- | --- | --- | --- |
| `vstock.event.llm-provider` | `EVENT_LLM_PROVIDER` | `none` | `gemini`면 Gemini(`GeminiEventLlmClient`, 키는 `GEMINI_API_KEY`)로, `fake`면 고정 샘플(`FakeEventLlmClient`)로 사건을 만든다. `none`이면 만들지 않는다 |
| `vstock.event.scheduler.auto-run` | `EVENT_SCHEDULER_AUTO_RUN` | `false` | `true`면 위 작업을 스스로 실행한다 |

로컬에서 확인하려면 `EVENT_LLM_PROVIDER=fake EVENT_SCHEDULER_AUTO_RUN=true`로 띄운다. 운영은 `EVENT_LLM_PROVIDER=gemini EVENT_SCHEDULER_AUTO_RUN=true`와 `GEMINI_API_KEY`를 함께 넣는다. Gemini 호출이 실패하면 저장하지 않고 기록만 남기며, 연간 일정은 다음 기동 때 다시 시도한다. 기동 직후 연간 일정이 생기고, 첫 사건은 다음 장 시작에 공개된다.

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
4. 정산 트랜잭션 하나: 수신함 행 잠금 → 회원(ID 오름차순) → 주문(ID 오름차순) 잠금 → 체결마다 `trades` 저장, 양쪽 `filledQuantity`·상태, 회원 잔고·보유 주식(봇은 `bot_holdings`) 갱신, `TradeEvent`·`TradeSettledEvent` 발행 → 수신함 `processed=true`
5. 커밋 뒤 `TradeEvent`가 현재가·봉·`price:{id}` 푸시로 이어진다(`trades[]` 순서대로).

- 부분체결은 `PENDING` + `filledQuantity > 0`, 부분체결 후 취소는 `CANCELED` + `filledQuantity > 0`이다. 엔진 거절이나 미전송 주문은 `REJECTED`(예약 없음)다.
- 매수 체결은 체결가로 잔고를 차감하고 평균 매입단가를 가중 평균으로 다시 계산한다. 지정가와의 차액은 예약에서 풀린다. 매도 체결은 잔고를 늘리고 보유 수량을 줄인다(0이면 행 삭제).
- 봇은 무제한 자금 모델이라 잔고는 바꾸지 않는다. 보유 주식은 페르소나별 풀(`bot_holdings`)로 `BotHoldingService`가 반영한다(아래 [AI 투자자 봇](#ai-투자자-봇)).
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
- `RealEngineIntegrationTest`: 실제 엔진 바이너리를 띄워 주문부터 정산, SSE 시세·봉 푸시, 엔진 재시작 복구까지 확인한다. 바이너리 경로가 있을 때만 실행한다.

```bash
VSTOCK_ENGINE_BINARY=<엔진 저장소>/build/dev/app/matching_engine_server ./gradlew test
```

---

## AI 투자자 봇

페르소나 3종(공격형 `AGGRESSIVE` / 안정형 `CONSERVATIVE` / 추세추종형 `MOMENTUM`) × 매수·매도 = 봇 6개가 종목 1개에 지정가 주문을 낸다. 봇은 회원이 아니며 주문은 `orders`에 `trader_type = BOT`으로 남는다. 봇 현금은 무제한이고 주식만 페르소나별 보유 풀(`bot_holdings`, 같은 페르소나의 매수·매도 봇이 공유)로 추적한다. 설정은 `application.yml`의 `vstock.bot.*`에 주석과 함께 있다.

### 실행

봇은 **체결 엔진이 연결돼 있을 때만** 돈다(`VSTOCK_ENGINE_ENABLED=true`, 위 [체결 엔진 연동](#체결-엔진-연동)). 엔진이 꺼져 있으면(기본값) 장이 열려도 봇은 주문하지 않는다.

기본 장 시간은 09:00~17:00(주말 구분 없음)이다. 바로 확인하려면 장 시간을 지금 기준으로 덮어쓴다.

```bash
OPEN=$(date -v+1M +%H:%M); CLOSE=$(date -v+31M +%H:%M); echo "개장 $OPEN / 폐장 $CLOSE"
./gradlew bootRun --args="--vstock.bot.market.open-time=$OPEN --vstock.bot.market.close-time=$CLOSE --spring.jpa.show-sql=false" 2>&1 \
  | tee logs/app.log | grep --line-buffered -E "^[0-9:]{8}  (매수|매도|체결)|개장|폐장|ERROR"
```

- 개장 전 약 1분은 거래 줄이 안 나오는 게 정상이다. 봇 전체가 분당 약 20번 깨어나고 그중 일부만 주문하므로 10~20초씩 줄이 없는 것도 정상이다.
- 폐장 전에 Ctrl+C로 끄면 폐장 절차(봇·회원 주문 취소, 기준가 저장, 일별 요약)가 돌지 않는다. 남은 봇 주문과 그날 가격제한폭 밖의 회원 주문은 다음 개장 때 봇을 시작하기 전에 정리된다.

### 장 운영 (`MarketSession`)

1초마다 시각과 엔진 상태를 확인한다(`MarketSessionTicker`). 개장·폐장 처리는 엔진 취소 결과를 기다릴 수 있어 `@Scheduled` 스레드가 아니라 전용 스레드(`market-session`)에서 한다.

| 시점 | 처리 |
| --- | --- |
| 개장 | 봇 파라미터 받기·검증·`bot_parameters` 저장 → (엔진 준비 시) 남은 봇 미체결 주문 취소 → 그날 가격제한폭 밖의 회원 미체결 주문 취소(폐장 취소를 못 한 경우의 안전장치) → 봇 시작 |
| 장중 뉴스 공개 | 시장 전체 뉴스나 상장 종목 업종 뉴스가 공개되면(`NewsPublishedEvent`) 봇 파라미터를 개장 때와 같은 절차로 다시 받아 저장하고(`validFrom`은 지금), 봇이 돌고 있으면 멈춰 봇 주문을 엔진을 거쳐 취소한 뒤 새 값으로 다시 시작한다. 같은 분에 여러 건이면 1초 동안 모아 한 번만 다시 정한다. 폐장 처리(회원 주문 취소·기준가·적정가)는 하지 않는다 |
| 장중 엔진 연결 끊김 | 봇만 중지한다. 끊긴 동안에는 엔진에 취소를 보낼 수 없다 |
| 장중 엔진 다시 준비 | 봇 주문을 엔진을 거쳐 전부 취소하고 봇을 다시 시작한다 |
| 폐장 | 봇 중지 → 봇·회원 미체결 주문 취소(회원 주문은 그날만 유효) → 종가(마지막 체결가, 없으면 `stocks.current_price`)를 `stocks.base_price`(다음 날 기준가)로 저장. 종가가 그날 가격제한폭 밖이면 상·하한가로 맞춰 저장한다(종가와 폐장 이벤트 값은 그대로) → 일별 요약 CSV |

미체결 주문 정리는 **봇 주문만** 대상이다. 회원 주문은 건드리지 않는다. `vstock.bot.market-session.auto-run=false`면 자동 운영을 끈다(테스트 설정).

#### 멈춘 가격 자동 복구 (`MarketPriceRecovery`)

현재가는 체결이 있어야 움직이므로, 봇이 거래할 수 없는 가격에 묶이면 봇끼리는 빠져나올 수 없다. 장중에 5분간 체결이 없고 매수·매도 한쪽의 예상 주문이 5분에 1건도 안 되는 가격이면, 현재가를 봇들의 P50 평균으로 되돌리고 봇 주문을 정리한 뒤 봇을 다시 시작한다(`WARN` 로그).

- 되돌린 가격이 그날 가격제한폭 밖일 때만 기준가도 같은 값으로 바꾼다.
- 회원 주문은 취소하지 않는다. 되돌린 가격보다 비싸게 걸린 회원 매수 주문은 봇의 매도와 그 가격에 체결될 수 있다.
- 체결이 아니므로 봉과 거래량에는 남지 않는다.

#### 장 시간 연장 `GET·PUT /stocks/market-hours`

`PUT /stocks/market-hours` `{"extended": true}`로 장 시간을 00:00~23:59(사실상 24시간)로 늘리고, `false`로 정규장(`vstock.bot.market`)으로 되돌린다. 응답은 `{extended, openTime, closeTime}`이다. 조회는 누구나, 변경은 로그인한 회원이면 누구나 할 수 있다(관리자 권한이 아직 없다).

- 재시작 없이 1초 안에 반영된다. 정규장 시간 밖에서 켜면 바로 개장하고, 끄면 바로 폐장한다(기준가·일별 자산도 그때 저장된다).
- `market_hours_settings`에 저장해 재시작해도 유지된다. 설정을 읽지 못하면 정규장으로 운영한다.

### 의사결정 (`BotDecisionMaker`)

```
u ~ U(0, 100),  C = 현재가(마지막 체결가)
매수: 의향가 r = P50 + (50 − u)·step,  r ≥ C 이면 매수.  확률 p = clamp(50 + (P50 − C)/step, 0, 100)%
매도: 의향가 r = P50 − (50 − u)·step,  r ≤ C 이면 매도.  확률 p = clamp(50 + (C − P50)/step, 0, 100)%
주문 가격: 매수 = min(r 호가 내림, C + band), 매도 = max(r 호가 올림, C − band) → 가격제한폭(기준가 ±30%) 밖이면 주문 안 함
수량 = 1 + (확률 p' = min(p, 0.70)로 성공하는 동안 반복), 매도는 매도 가능 수량까지
```

| 페르소나 | 매수 봇 (P50 / step / 분당 N) | 매도 봇 | band |
| --- | --- | --- | --- |
| AGGRESSIVE | 10000 / 10 / 6 | 10000 / 10 / 6 | 60원 |
| CONSERVATIVE | 9900 / 40 / 1 | 10100 / 40 / 1 | 20원 |
| MOMENTUM | 10000 / 20 / 3 | 10000 / 20 / 3 | 40원 |

- 호출 간격은 평균 `60/N`초의 지수분포다. 스레드 1개짜리 스케줄러(`BotRunner`)가 모든 봇을 돌린다.
- 전체 봇 합산 초당 5건을 넘는 주문은 건너뛴다(`OrderRateLimiter`).
- 파라미터는 하루 1회 개장 때 받는다. `GEMINI_API_KEY`가 있으면 Gemini에게 묻고(아래 [LLM 봇 파라미터](#llm-봇-파라미터)), 없으면 설정값(`FixedBotParameterProvider`)을 쓴다. 검증에 실패하면 그 봇의 최근 값을 오늘 날짜로 다시 저장해 쓰고, 최근 값도 없으면 그 봇은 그날 쉰다.

### LLM 봇 파라미터

개장 때 Gemini를 한 번 불러 봇 6개의 값을 정한다(`infra/llm/GeminiBotParameterProvider`). `.env`나 환경변수에 `GEMINI_API_KEY`를 넣으면 켜지고, 없으면 `vstock.bot.parameters`의 고정값을 쓴다. 키 발급은 [Google AI Studio](https://aistudio.google.com/apikey). 무료 등급은 보낸 내용이 Google 서비스 개선에 쓰일 수 있으므로 회원 정보는 보내지 않는다(종목 시세와 봇 값만 보낸다).

| 단계 | 처리 |
| --- | --- |
| 질문 | 페르소나 성향, 현재가, 적정가, 최근 일봉 5개, 오늘의 뉴스, 봇의 지금 값과 허용 범위. **적정가에서 주문할 확률**, `priceStep`, `ratePerMinute`와 뉴스가 가치에 주는 영향 `newsImpactPercent`(%)를 묻는다 |
| P50 계산 | 확률식을 거꾸로 풀어 계산한다. 중심 `A = 적정가 × (1 + 뉴스 영향)`, 매수 `P50 = A + (p − 50)·step`, 매도 `P50 = A − (p − 50)·step`. 뉴스 영향은 그날 사건이 있을 때만 쓰고 ±5%로 자른다 |
| 범위 보정 | 확률 20~80%, step·rate는 설정값의 0.5~2배이면서 이전 값의 0.5~2배, P50은 가격제한폭 안 |
| 실패 | 일시적인 오류(붐빌 때의 503 등)나 형식 오류면 3초 뒤 다시, 모두 3번까지 부른다. 그래도 실패하거나, 응답에서 빠지거나, 결론(`stance`)과 확률이 어긋난 봇은 이전 값을, 이전 값도 없으면 설정값을 쓴다. LLM 실패로 개장이나 앱 기동이 멈추지 않는다 |

P50의 중심을 현재가가 아니라 적정가(종목 가치, `stocks.fair_price`)에 두는 이유는, 현재가에 묶으면 한 번 튄 체결가(12/28 20,000원 체결)가 다음 날 봇의 정상 가격이 돼 되돌아오지 않기 때문이다. 적정가에 두면 현재가가 적정가보다 비쌀 때 매도 확률이 커져 가격이 돌아온다.

적정가는 폐장 때 `FairPriceService`가 갱신한다(`vstock.bot.fair-price`). 그날 1분봉의 거래량 가중 평균가(봉마다 (고가+저가+종가)/3)를 구해 `새 가치 = 0.8 × 가치 + 0.2 × 평균가`로 누적 반영하고, 하루 변화는 ±5% 안으로 자른다. 거래량이 적은 튄 체결은 평균가를 거의 움직이지 않고, 가격이 며칠 이어지면 가치가 천천히 따라간다. 체결이 없던 날은 그대로 둔다. 값이 비어 있으면(칼럼이 생기기 전 데이터) 기준가를 쓴다. 뉴스 영향은 저장하지 않고 사건이 진행 중인 날마다 그날 중심에만 더한다. 키가 없을 때 쓰는 고정값(`FixedBotParameterProvider`)은 적정가와 관계없이 설정값 그대로다.

P50을 직접 묻지 않는 이유는, 매도 봇에서 "더 팔겠다"고 답하면서 P50을 올려 실제로는 덜 팔게 되는 일이 반복됐기 때문이다. 확률은 클수록 많이 주문한다는 뜻이 매수·매도에 똑같다.

LLM 호출은 트랜잭션 밖(`prepareTodayParameters`)에서 하고, 그다음 검증·저장한다. 정한 값과 이유는 `LLM 봇 파라미터` 로그로 남는다. 장중에 앱을 다시 켜면 개장 처리와 함께 다시 부르고, 장중에 뉴스가 공개될 때도 다시 부른다.

### 주문과 보유 주식

- 주문 저장(매도면 보유 행을 잠그고 매도 가능 수량을 다시 확인해 예약) → **커밋** → 엔진 제출. 회원 주문과 같은 순서다.
- 체결·엔진 취소 확정·거절·미전송 시 `BotHoldingService`가 `bot_holdings`의 보유·예약 수량을 맞춘다. 검증 지표: 회원과의 거래가 없으면 봇 보유 수량 합은 항상 100,000주다.

### 로그

**실시간 거래 로그** (`vstock.trade`, `logging.level.vstock.trade`: `INFO` 켜짐 / `WARN` 꺼짐, 테스트는 `WARN`)

```
17:37:05  매수 |  9,920원 x   3주 | 봇   CONSERVATIVE_BUYER  #150    | 의향가 11,438 → 범위로 조정
17:37:06  매수 | 10,050원 x  10주 | 회원 USER#3              #102
17:37:06  체결 |  9,920원 x   1주 | CONSERVATIVE_BUYER  #150    ← MOMENTUM_SELLER     #151    | #1
```

체결 줄의 `#번호`는 엔진 체결 ID, 같은 페르소나의 봇끼리 체결되면 `| 자기체결`이 붙는다.

**시장 검증 CSV** (`vstock.bot.market-log.directory`, 기본 `logs/market`, git 제외)

| 파일 | 컬럼 |
| --- | --- |
| `{날짜}/candles.csv` | `minute, open, high, low, close, volume, fill_count` (체결 없는 분도 직전 가격·거래량 0) |
| `{날짜}/persona_stats.csv` | `minute, persona, buy_orders, sell_orders, bought_quantity, sold_quantity, holding, buy_probability, sell_probability` |
| `daily_summary.csv` | `date, base_price, close, high, low, volume, fill_count, self_trade_volume, self_trade_ratio`(수량 기준 %) |

### 플레이그라운드

DB 없이 봇 하나의 의사결정을 가상 시간으로 시뮬레이션한다. 현재가는 고정이고 체결은 없다.

```bash
./gradlew botPlayground -Pprice=9800 -Pmid=10000 -Pstep=20 -Prate=3 -Pband=40 -Pseed=42
```

| 옵션 | 기본값 | 설명 |
| --- | --- | --- |
| `price` | 10000 | 현재가(= 기준가) |
| `mid` / `step` / `rate` | 10000 / 20 / 3 | P50 / step / 분당 N |
| `side` | BOTH | `BUY`, `SELL`, `BOTH` |
| `minutes` | 10 | 시뮬레이션 시간(분) |
| `holding` | 1000 | 매도 가능 수량 |
| `band` | 40 (MOMENTUM 설정값) | 주문 가격 범위(원) |
| `seed` | 무작위 | 출력된 시드로 같은 결과를 재현한다 |

### 테스트

이번에 추가한 봇 테스트는 DB 없이 돈다(`domain/bot/repository`의 기존 Repository 테스트만 MySQL이 필요하다). 플레이그라운드는 `playground` 태그라 `./gradlew test`에서 빠진다.

```bash
./gradlew test --tests "com.example.vstock.domain.bot.decision.*" --tests "com.example.vstock.domain.bot.entity.*" \
  --tests "com.example.vstock.domain.bot.service.*" --tests "com.example.vstock.domain.bot.runner.*" \
  --tests "com.example.vstock.global.log.*" --tests "com.example.vstock.global.common.*" \
  --tests "com.example.vstock.global.config.*" --tests "com.example.vstock.infra.marketlog.*" \
  --tests "*OrderCommandServiceBotTest" --tests "com.example.vstock.infra.llm.*"
```
