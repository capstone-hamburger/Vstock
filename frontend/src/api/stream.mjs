// SSE(/stream) 연결. 종목 화면은 REST로 스냅샷을 받고 이 연결로 변경분만 받는다.
//   price:{stockId}               → {stockId, price, quantity, executedAt(epoch ms)}
//   candles:{stockId}:{interval}  → {time, open, high, low, close, volume, finalized, seq}
//   orderbook:{stockId}           → {stockId, asks:[{price, quantity}], bids:[...]} (바뀌었을 때만)
// 받을 토픽은 연결할 때 쿼리(/stream?topics=a,b)로 정한다. 서버에서 클라이언트로만 흐른다.
//
// 연결은 앱 전체에서 하나만 쓴다. 구독 토픽이 바뀌면(종목·봉 간격 전환) 같은 틱 안의 변경을 모아
// 새 토픽 목록으로 한 번 다시 연결한다. 끊겼다 복구된 경우와 첫 연결에서만 onConnect 콜백을 불러,
// 놓친 값을 REST로 다시 받게 한다. 토픽 변경으로 다시 연결한 경우에는 부르지 않는다.
export const topics = {
  price: stockId => `price:${stockId}`,
  candles: (stockId, interval) => `candles:${stockId}:${interval}`,
  orderbook: stockId => `orderbook:${stockId}`,
};

export const defaultStreamUrl = '/stream';

const CLOSED = 2;
const RETRY_MS = 3000;

export function createMarketStream({
  url = defaultStreamUrl, onStatus = () => {}, EventSourceType = globalThis.EventSource,
  retryMs = RETRY_MS, schedule = queueMicrotask,
} = {}) {
  const wanted = new Map(); // topic → Set<listener>
  const connectListeners = new Set();
  let source = null, openedKey = '', stopped = true, connected = false;
  let needResync = true, syncQueued = false, retryTimer = null;

  const keyOf = () => [...wanted.keys()].sort().join(',');

  function close() {
    if (source) { source.close(); source = null; }
    openedKey = '';
  }

  function setConnected(value) {
    if (connected === value) return;
    connected = value;
    onStatus(value);
  }

  function sync() {
    syncQueued = false;
    if (stopped) return;
    const key = keyOf();
    if (source && key === openedKey) return;
    clearTimeout(retryTimer);
    close();
    if (!key) { setConnected(false); return; }

    const current = new EventSourceType(`${url}?topics=${encodeURIComponent(key)}`);
    source = current;
    openedKey = key;
    for (const topic of wanted.keys()) {
      current.addEventListener(topic, event => {
        let payload;
        try { payload = JSON.parse(event.data); } catch { return; }
        for (const listener of wanted.get(topic) ?? []) listener(payload);
      });
    }
    current.onopen = () => {
      if (source !== current) return;
      setConnected(true);
      if (!needResync) return;
      needResync = false;
      for (const listener of connectListeners) listener();
    };
    current.onerror = () => {
      if (source !== current) return;
      setConnected(false);
      needResync = true;
      // 브라우저는 네트워크 오류면 스스로 다시 연결한다. 서버가 거절해 닫힌 경우에는 직접 다시 시도한다.
      if (current.readyState === CLOSED) {
        close();
        retryTimer = setTimeout(sync, retryMs);
      }
    };
  }

  function requestSync() {
    if (syncQueued || stopped) return;
    syncQueued = true;
    schedule(sync);
  }

  function subscribe(topic, listener) {
    let listeners = wanted.get(topic);
    if (!listeners) { listeners = new Set(); wanted.set(topic, listeners); requestSync(); }
    listeners.add(listener);
    return () => {
      const current = wanted.get(topic);
      if (!current) return;
      current.delete(listener);
      if (current.size) return;
      wanted.delete(topic);
      requestSync();
    };
  }

  return {
    start() { stopped = false; needResync = true; requestSync(); },
    stop() { stopped = true; clearTimeout(retryTimer); close(); setConnected(false); },
    get connected() { return connected; },
    onConnect(listener) { connectListeners.add(listener); return () => connectListeners.delete(listener); },
    subscribePrice: (stockId, listener) => subscribe(topics.price(stockId), listener),
    subscribeCandles: (stockId, interval, listener) => subscribe(topics.candles(stockId, interval), listener),
    subscribeOrderbook: (stockId, listener) => subscribe(topics.orderbook(stockId), listener),
  };
}

const MAX_RETRY_MS = 30000;
const sessionLostError = error => error?.status === 401 || error?.code === 'USER_MISMATCH';

/**
 * 내 주문 알림(/stream?ticket=). 브라우저 EventSource는 토큰 헤더를 못 붙여서, 연결할 때마다 일회용 티켓을 받는다.
 * 티켓은 한 번 쓰면 버려지므로 브라우저 자동 재연결(같은 URL)은 실패한다. 그래서 오류가 나면 바로 닫고 새 티켓으로
 * 다시 연결한다. 연결될 때마다 onConnect를 불러 끊긴 동안 놓친 변경을 목록 API로 다시 받게 한다.
 * 이벤트 이름은 orders:{userId}, 데이터는 GET /users/me/orders의 항목과 같다.
 * 같은 연결로 내 알림(notifications:{userId}, 데이터는 GET /users/me/notifications의 항목)도 받아 onNotification에 넘긴다.
 *
 * @param fetchTicket () => Promise<string>
 * @param onAuthError 티켓을 받다 401·계정 변경이 나면 부른다. 이때는 다시 시도하지 않는다.
 */
export function createOrderStream({
  userId, fetchTicket, onOrder = () => {}, onNotification = () => {}, onConnect = () => {}, onStatus = () => {}, onAuthError = () => {},
  url = defaultStreamUrl, EventSourceType = globalThis.EventSource, retryMs = RETRY_MS,
  setTimer = (fn, ms) => setTimeout(fn, ms), clearTimer = id => clearTimeout(id),
}) {
  let source = null, stopped = true, connected = false, timer = null, attempt = 0, generation = 0;

  function setConnected(value) {
    if (connected === value) return;
    connected = value;
    onStatus(value);
  }

  function close() {
    if (source) { source.close(); source = null; }
  }

  function retry() {
    if (stopped || timer !== null) return;
    const wait = Math.min(MAX_RETRY_MS, retryMs * 2 ** Math.min(attempt, 4));
    attempt++;
    timer = setTimer(() => { timer = null; connect(); }, wait);
  }

  async function connect() {
    if (stopped || !EventSourceType) return;
    const current = ++generation;
    let ticket;
    try {
      ticket = await fetchTicket();
    } catch (error) {
      if (stopped || current !== generation) return;
      if (sessionLostError(error)) { stop(); onAuthError(error); return; }
      retry();
      return;
    }
    if (stopped || current !== generation) return;
    const opened = new EventSourceType(`${url}?ticket=${encodeURIComponent(ticket)}`);
    source = opened;
    opened.addEventListener(`orders:${userId}`, event => {
      let payload;
      try { payload = JSON.parse(event.data); } catch { return; }
      onOrder(payload);
    });
    opened.addEventListener(`notifications:${userId}`, event => {
      let payload;
      try { payload = JSON.parse(event.data); } catch { return; }
      onNotification(payload);
    });
    opened.onopen = () => {
      if (source !== opened) return;
      attempt = 0;
      setConnected(true);
      onConnect();
    };
    opened.onerror = () => {
      if (source !== opened) return;
      close();
      setConnected(false);
      retry();
    };
  }

  function stop() {
    stopped = true;
    generation++;
    if (timer !== null) { clearTimer(timer); timer = null; }
    close();
    setConnected(false);
  }

  return {
    start() { if (!stopped) return; stopped = false; attempt = 0; connect(); },
    stop,
    get connected() { return connected; },
  };
}
