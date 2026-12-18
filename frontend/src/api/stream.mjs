// STOMP over WebSocket(/ws) 연결. 종목 화면은 REST로 스냅샷을 받고 이 연결로 변경분만 받는다.
//   /topic/stocks/{stockId}/price              → {stockId, price, quantity, executedAt(epoch ms)}
//   /topic/stocks/{stockId}/candles/{interval} → {time, open, high, low, close, volume, finalized, seq}
// 구독은 연결이 끊겨도 기억해 두고 다시 연결되면 자동으로 다시 건다. 끊긴 동안 놓친 값은
// onConnect 콜백에서 REST로 다시 받아야 한다.
import {Client} from '@stomp/stompjs';

export const destinations = {
  price: stockId => `/topic/stocks/${stockId}/price`,
  candles: (stockId, interval) => `/topic/stocks/${stockId}/candles/${interval}`,
};

export function defaultBrokerUrl(location = globalThis.location) {
  return `${location.protocol === 'https:' ? 'wss:' : 'ws:'}//${location.host}/ws`;
}

export function createMarketStream({brokerURL = defaultBrokerUrl(), onStatus = () => {}, ClientType = Client} = {}) {
  const wanted = new Map(); // destination → {listeners:Set, subscription}
  const connectListeners = new Set();
  let stopped = false;

  const client = new ClientType({
    brokerURL,
    reconnectDelay: 3000,
    connectionTimeout: 6000,
    heartbeatIncoming: 10000,
    heartbeatOutgoing: 10000,
    debug: () => {},
  });

  function attach(destination, entry) {
    entry.subscription = client.subscribe(destination, message => {
      let payload;
      try { payload = JSON.parse(message.body); } catch { return; }
      for (const listener of entry.listeners) listener(payload);
    });
  }

  client.onConnect = () => {
    if (stopped) return;
    for (const [destination, entry] of wanted) attach(destination, entry);
    onStatus(true);
    for (const listener of connectListeners) listener();
  };
  const down = () => { for (const entry of wanted.values()) entry.subscription = null; if (!stopped) onStatus(false); };
  client.onWebSocketClose = down;
  client.onWebSocketError = down;
  client.onStompError = down;

  function subscribe(destination, listener) {
    let entry = wanted.get(destination);
    if (!entry) {
      entry = {listeners: new Set(), subscription: null};
      wanted.set(destination, entry);
      if (client.connected) attach(destination, entry);
    }
    entry.listeners.add(listener);
    return () => {
      entry.listeners.delete(listener);
      if (entry.listeners.size) return;
      wanted.delete(destination);
      try { entry.subscription?.unsubscribe(); } catch { /* 이미 끊긴 연결 */ }
    };
  }

  return {
    start() { stopped = false; client.activate(); },
    stop() { stopped = true; onStatus(false); void client.deactivate(); },
    get connected() { return client.connected; },
    onConnect(listener) { connectListeners.add(listener); return () => connectListeners.delete(listener); },
    subscribePrice: (stockId, listener) => subscribe(destinations.price(stockId), listener),
    subscribeCandles: (stockId, interval, listener) => subscribe(destinations.candles(stockId, interval), listener),
  };
}
