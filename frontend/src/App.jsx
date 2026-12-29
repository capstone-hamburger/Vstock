import React, {useCallback, useEffect, useMemo, useRef, useState} from 'react';
import {createApiClient, createStorageTokenStore, sessionChanged} from './api/client.mjs';
import {createVstockApi, liveAccount, toOrder} from './api/vstock.mjs';
import {createMarketStream, createOrderStream} from './api/stream.mjs';
import NotificationBell from './components/NotificationBell.jsx';
import {addNotification, clearUpTo, emptyNotifications, toNotification} from './lib/notifications.mjs';
import {useAccount, useCandles, useEquityHistory, useOrderBook, useOrderFeed, useOrderPolling, useStocks, useChartNews} from './hooks.js';
import {Emblem, Empty, Icon, Modal} from './components/common.jsx';
import MarketHoursToggle from './components/MarketHoursToggle.jsx';
import Login from './pages/Login.jsx';
import Exchange from './pages/Exchange.jsx';
import Portfolio from './pages/Portfolio.jsx';
import Competitions from './pages/Competitions.jsx';
import News from './pages/News.jsx';
import {fmt, money, kst} from './lib/format.mjs';
import {cancelResultMessage, canCancel, isOpen, loadPendingOrder, savePendingOrder, upsertOrder} from './lib/orders.mjs';
import {findCancelTarget, isSessionLost, verifyCancellation} from './lib/order-feed.mjs';
import {createSessionSync, randomId} from './lib/session.mjs';

const sessionSync = createSessionSync(window);
const isCurrentSession = session => session.revision === sessionSync.revision();
const localStore = (() => { try { return window.localStorage; } catch { return null; } })();
// 액세스 토큰은 localStorage에 둬서 탭끼리 같은 로그인을 쓴다. 화면별 로그인 상태(SESSION_KEY)는 탭마다 sessionStorage에 둔다.
const api = createVstockApi(createApiClient({isCurrentSession, tokenStore: createStorageTokenStore(localStore)}));
const sessionStore = (() => { try { return window.sessionStorage; } catch { return null; } })();
const SESSION_KEY = 'vstock-session';
const pages = {exchange: '거래소', portfolio: '내 자산', competitions: '투자 대회', news: '시장 뉴스'};
const descriptions = {
  exchange: '나의 주문으로 움직이는 시장, 투자자들과 함께 만들어 보세요.',
  portfolio: '작은 판단이 쌓여 만들어지는 나만의 포트폴리오.',
  competitions: '하나의 시장에서 함께 거래하고, 기간별 성과를 확인하세요.',
  news: '가격 너머의 이야기를 읽고, 다음 주문을 생각해 보세요.',
};

function readSession() {
  try {
    const saved = JSON.parse(sessionStore?.getItem(SESSION_KEY));
    return typeof saved?.email === 'string' && saved.email ? {...saved, revision: saved.revision ?? null} : null;
  } catch { return null; }
}

function Heading({page, onGuide, children}) {
  return <div className="page-heading"><div><h1>{pages[page]}</h1><p>{descriptions[page]}</p></div><div className="heading-actions">{children}<button className="button secondary small" onClick={onGuide}><Icon name="spark" size={15}/> 이용 가이드</button></div></div>;
}

function useClock() {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => { const timer = setInterval(() => setNow(Date.now()), 1000); return () => clearInterval(timer); }, []);
  return kst(now);
}

/** 기업 소개(GET /stocks/{id}/profile). 모든 종목은 교육용 가상 기업이다. */
function CompanyProfile({stock}) {
  const [state, setState] = useState({profile: null, error: ''});
  useEffect(() => {
    let active = true;
    api.fetchCompany(stock.id)
      .then(profile => { if (active) setState({profile, error: ''}); })
      .catch(failure => { if (active) setState({profile: null, error: failure.message}); });
    return () => { active = false; };
  }, [stock.id]);
  const {profile, error} = state;
  return <div className="modal-body">
    <span className="pill">교육용 가상 기업</span>
    <h3 className="modal-lead">{stock.name} 기업 소개</h3>
    {error ? <div className="form-error" role="alert">{error}</div>
      : !profile ? <p className="muted" role="status">기업 소개를 불러오고 있어요.</p>
      : <>
        <div className="modal-summary"><span>종목 코드<b>{profile.symbol || '—'}</b></span><span>섹터<b>{profile.sector}</b></span></div>
        <p>{profile.description || '아직 등록된 기업 소개가 없어요.'}</p>
      </>}
  </div>;
}

function Market({session, onSessionLost, onLogout}) {
  const [page, setPage] = useState(() => pages[location.hash.slice(1)] ? location.hash.slice(1) : 'exchange');
  const [stockId, setStockId] = useState(null), [period, setPeriod] = useState('1m');
  // 서버 목록 API가 없을 때(404) 보여 줄, 이 화면에서 받은 주문·취소 응답
  const [localOrders, setLocalOrders] = useState([]);
  const [pendingOrder, setPendingOrder] = useState(() => loadPendingOrder(sessionStore, session));
  const running = useRef(false);
  const [modal, setModal] = useState(null), [busy, setBusy] = useState(false), [error, setError] = useState(''), [toasts, setToasts] = useState([]);
  const [streamReady, setStreamReady] = useState(false);
  const toastId = useRef(0);
  const clock = useClock();

  const stream = useMemo(() => createMarketStream({onStatus: setStreamReady}), []);
  useEffect(() => { stream.start(); return () => stream.stop(); }, [stream]);
  const {stocks, error: stocksError} = useStocks(api, stream, true);
  useEffect(() => { if (stocks?.length && !stocks.some(s => s.id === stockId)) setStockId(stocks[0].id); }, [stocks, stockId]);
  const chart = useCandles(api, stream, stockId, period);

  // 부모가 매 렌더마다 새 onSessionLost를 넘겨도 아래 조회 함수들이 바뀌지 않게 최신 값만 참조한다.
  const sessionLostRef = useRef(onSessionLost);
  sessionLostRef.current = onSessionLost;
  const sessionLost = useCallback(failure => {
    sessionLostRef.current(failure.status === 401 ? '세션이 만료됐어요. 다시 로그인해 주세요.' : failure.message);
  }, []);
  const accountState = useAccount(api, session, {onSessionLost: sessionLost});
  const refreshAccount = accountState.refresh;
  const account = useMemo(() => liveAccount(accountState.account, stocks ?? []), [accountState.account, stocks]);
  const equity = useEquityHistory(api, session, 30, {onSessionLost: sessionLost});
  const orderBook = useOrderBook(api, stream, stockId);
  const chartNews = useChartNews(api.fetchNews, stocks?.find(s => s.id === stockId)?.sectorCode, chart.candles[0]?.time);
  const competitionLoaders = useMemo(() => ({
    fetchCompetitions: () => api.fetchCompetitions(),
    fetchLeaderboard: async id => {
      try { return await api.fetchLeaderboard(id, {}, session); }
      catch (failure) { if (isSessionLost(failure)) sessionLost(failure); throw failure; }
    },
  }), [session, sessionLost]);
  const newsLoaders = useMemo(() => ({fetchNews: query => api.fetchNews(query), fetchNewsDetail: id => api.fetchNewsDetail(id)}), []);
  const loadOpen = useCallback(({cursor, size = 100}) => api.fetchMyOrders({status: 'PENDING', cursor, size}, session), [session]);
  const loadAll = useCallback(query => api.fetchMyOrders(query, session), [session]);
  const openFeed = useOrderFeed(loadOpen, {keep: isOpen, onSessionLost: sessionLost});
  const allFeed = useOrderFeed(loadAll, {onSessionLost: sessionLost});
  const refreshOrders = useCallback(options => { openFeed.feed.refresh(options); allFeed.feed.refresh(options); }, [openFeed.feed, allFeed.feed]);
  const ordersReady = openFeed.status !== 'unavailable' && allFeed.status !== 'unavailable';
  // 내 주문 알림 스트림. 연결된 동안은 받은 주문을 바로 반영하고, 끊긴 동안만 아래 재조회(폴링)로 버틴다.
  const [orderStreamReady, setOrderStreamReady] = useState(false);
  // 상단 알림. 연결될 때마다 목록을 다시 받고, 연결된 동안은 SSE로 받은 알림을 더한다.
  const [notifications, setNotifications] = useState(emptyNotifications);
  const loadNotifications = useCallback(() => {
    api.fetchNotifications(session)
      .then(next => { if (isCurrentSession(session)) setNotifications(next); })
      .catch(failure => { if (failure?.status === 401 || failure?.code === 'USER_MISMATCH') sessionLost(failure); });
  }, [session]);
  const readNotifications = useCallback(upTo => {
    setNotifications(current => clearUpTo(current, upTo));
    api.clearNotifications(upTo, session).catch(() => loadNotifications());
  }, [session, loadNotifications]);
  const orderEvents = useRef(null);
  orderEvents.current = {
    order: response => {
      if (!isCurrentSession(session)) return;
      const order = toOrder(response);
      openFeed.feed.applyEvent(order); allFeed.feed.applyEvent(order);
      setLocalOrders(current => current.some(o => o.id === order.id) ? upsertOrder(current, order) : current);
      refreshAccount();
    },
    notification: response => {
      if (!isCurrentSession(session)) return;
      setNotifications(current => addNotification(current, toNotification(response)));
    },
    connect: () => { refreshOrders({force: true}); refreshAccount(); loadNotifications(); },
    lost: sessionLost,
  };
  useEffect(() => {
    const orderStream = createOrderStream({
      userId: session.userId,
      fetchTicket: () => api.createStreamTicket(session),
      onOrder: response => orderEvents.current.order(response),
      onNotification: response => orderEvents.current.notification(response),
      onConnect: () => orderEvents.current.connect(),
      onAuthError: failure => orderEvents.current.lost(failure),
      onStatus: setOrderStreamReady,
    });
    orderStream.start();
    return () => orderStream.stop();
  }, [session]);
  const polling = ordersReady && !orderStreamReady;
  useOrderPolling(stream, polling && openFeed.loaded ? openFeed.orders.filter(isOpen).map(o => o.stockId) : [], refreshOrders, {enabled: polling});
  const fetchTrades = useCallback(async orderId => {
    try { return await api.fetchOrderTrades(orderId, session); }
    catch (failure) { if (isSessionLost(failure)) sessionLost(failure); throw failure; }
  }, [session, sessionLost]);
  const history = ordersReady ? {
    open: openFeed, all: allFeed, fetchTrades,
    retry: () => refreshOrders({force: true}),
  } : null;

  useEffect(() => { function onHash() { if (pages[location.hash.slice(1)]) setPage(location.hash.slice(1)); } addEventListener('hashchange', onHash); return () => removeEventListener('hashchange', onHash); }, []);
  useEffect(() => { window.scrollTo(0, 0); document.getElementById('view')?.focus({preventScroll: true}); }, [page]);

  const notify = useCallback((message, kind = 'success') => {
    const id = ++toastId.current;
    setToasts(items => [...items.slice(-3), {id, message, kind}]);
    setTimeout(() => setToasts(items => items.filter(t => t.id !== id)), 6500);
  }, []);
  function navigate(next) { setPage(next); location.hash = next; }
  function select(id) { setStockId(id); navigate('exchange'); }
  function close() { if (!busy) { setModal(null); setError(''); } }

  function rememberIntent(intent) {
    savePendingOrder(sessionStore, session, intent);
    setPendingOrder(intent);
  }

  async function run(action, success, intent) {
    if (running.current || busy) return;
    running.current = true;
    if (intent) rememberIntent(intent);
    setBusy(true); setError('');
    try {
      const order = await action();
      if (!isCurrentSession(session)) return;
      setLocalOrders(current => upsertOrder(current, order));
      openFeed.feed.apply(order); allFeed.feed.apply(order);
      refreshOrders({force: true});
      refreshAccount();
      if (intent) rememberIntent(null);
      setModal(null);
      notify(success(order), intent || order.status === 'CANCELED' ? 'success' : 'info');
    } catch (failure) {
      if (!isCurrentSession(session)) return;
      if (intent && failure.code === 'ORDER_RESULT_UNKNOWN') return;
      const lost = isSessionLost(failure);
      const retryBlocked = lost || [0, 403, 429].includes(failure.status);
      if (intent && !(pendingOrder && retryBlocked)) rememberIntent(null);
      if (lost) { sessionLost(failure); return; }
      // 취소 409(이미 체결·취소)처럼 서버 상태가 화면과 달라졌을 수 있어 목록을 다시 받는다.
      if (!intent) refreshOrders({force: true});
      setError(failure.message); notify(failure.message, 'error');
    } finally { running.current = false; setBusy(false); }
  }
  const stockName = (id, fallback) => stocks?.find(s => s.id === id)?.name || fallback || `종목 ${id}`;
  function submitOrder(order) {
    const intent = pendingOrder ?? {order, key: randomId()};
    return run(() => api.createOrder(intent, session),
      created => `${stockName(created.stockId)} ${created.side === 'buy' ? '매수' : '매도'} ${fmt(created.quantity)}주 주문을 접수했어요. (#${created.id})`, intent);
  }
  const cancelOrder = order => run(async () => {
    if (history) await verifyCancellation(order, loadAll);
    return api.cancelOrder(order.id, session);
  }, cancelResultMessage);

  const stock = stocks?.find(s => s.id === stockId);
  const content = stocksError ? <section className="panel"><Empty title="시장 데이터를 불러오지 못했어요.">{stocksError}</Empty></section>
    : !stocks ? <section className="panel"><Empty title="시장 데이터를 불러오고 있어요."/></section>
    : !stocks.length ? <section className="panel"><Empty title="등록된 종목이 없어요."/></section>
    : <>
      {page === 'exchange' && stock && <Exchange userId={session.userId} stocks={stocks} stockId={stockId} onSelect={select} chart={chart} period={period} setPeriod={setPeriod} book={orderBook.book} bookError={orderBook.error}
        orders={localOrders} history={history} onOrder={order => setModal({type: 'order', order})} onCancel={order => setModal({type: 'cancel', order})}
        onCompany={s => setModal({type: 'company', stock: s})} disabled={busy} orderPending={Boolean(pendingOrder)} streamReady={streamReady} account={account}
        news={chartNews} newsLoaders={newsLoaders}/>}
      {page === 'portfolio' && <Portfolio stocks={stocks} account={account} accountError={accountState.error} equity={equity} orders={localOrders} history={history} onSelect={select} onCancel={order => setModal({type: 'cancel', order})} disabled={busy}/>}
      {page === 'competitions' && <Competitions loaders={competitionLoaders}/>}
      {page === 'news' && <News loaders={newsLoaders} onExchange={() => navigate('exchange')}/>}
    </>;

  const modalStock = modal?.order && stocks?.find(s => s.id === modal.order.stockId);
  // 확인창이 열린 동안 재조회로 바뀐 잔량·취소 가능 여부를 반영한다.
  const cancelTarget = modal?.type === 'cancel'
    ? history ? findCancelTarget(modal.order.id, openFeed, allFeed) : localOrders.find(o => o.id === modal.order.id)
    : null;
  return <>
    <a className="skip-link" href="#view">본문으로 바로가기</a>
    <div className="app-shell">
      <aside className="rail" aria-label="주 메뉴"><nav id="navigation">{Object.entries(pages).map(([key, label]) => <a key={key} className={`rail-link ${page === key ? 'active' : ''}`} href={`#${key}`} aria-current={page === key ? 'page' : undefined}><span className="rail-icon"><Icon name={key} size={22}/></span><span>{label}</span></a>)}</nav></aside>
      <div className="main-shell">
        <header className="topbar">
          <a className="brandline" href="#exchange">V<span>stock</span></a>
          <div className="top-actions">
            <span className="market-status"><i/>{clock.date.replaceAll('-', '.')} · {clock.time}<span className="status-caption">KST</span></span>
            <span className={`stream-status ${streamReady ? 'connected' : 'reconnecting'}`} role="status">{streamReady ? '실시간 연결' : '연결 확인 중'}</span>
            <NotificationBell state={notifications} onRead={readNotifications}/>
            <span className="top-divider"/>
            <span className="profile-button" title={session.email}><span className="avatar">{session.email.slice(0, 1).toUpperCase()}</span><span>{session.email.split('@')[0]}님</span></span>
            <button className="text-button signout" onClick={() => setModal({type: 'logout'})} disabled={busy}>로그아웃</button>
          </div>
        </header>
        <main id="view" className={`page-frame page-${page}`} tabIndex="-1">
          <Heading page={page} onGuide={() => setModal({type: 'guide'})}>
            {page === 'exchange' && <MarketHoursToggle api={api} session={session} notify={notify} onSessionLost={sessionLost}/>}
          </Heading>
          {pendingOrder && <div className="connection-error">
            <span role="status">처리 결과 확인 중</span>
            <button className="button secondary small" disabled={busy} onClick={() => setModal({type: 'order', order: pendingOrder.order})}>주문 결과 확인</button>
          </div>}
          {content}
        </main>
        <footer className="market-footer"><div>
          <p><b>Vstock</b>가상 기업과 가상 자금으로 거래하는 모의투자</p>
          <p><button onClick={() => setModal({type: 'guide'})}>이용 안내</button><span>팀 hamburger</span></p>
        </div></footer>
      </div>
    </div>
    <div className="toast-stack" aria-live="polite">{toasts.map(toast => <div className={`toast ${toast.kind}`} key={toast.id}><Icon name={toast.kind === 'success' ? 'check' : 'spark'} size={18}/><span>{toast.message}</span></div>)}</div>
    {modal && <Modal title={{order: pendingOrder ? '처리 결과 확인 중' : '주문 확인', cancel: '주문 취소', company: '기업 소개', guide: '나의 첫 투자 가이드', logout: '로그아웃'}[modal.type]} onClose={close} busy={busy}>
      {error && <div className="modal-body"><div className="form-error" role="alert">{error}</div></div>}
      {modal.type === 'order' && <>
        <div className="modal-body">
          <Emblem stock={modalStock}/>
          <p className="modal-lead"><b>{fmt(modal.order.quantity)}주</b>를 {money(modal.order.price)}에 {modal.order.side === 'buy' ? '매수' : '매도'}{pendingOrder ? ' 주문' : '할까요?'}</p>
          <div className="modal-summary"><span>종목<b>{stockName(modal.order.stockId)}</b></span><span>주문 방식<b>지정가</b></span><span>주문 유효기간<b>오늘 장 마감까지</b></span><span>예상 금액<b>{money(modal.order.quantity * modal.order.price)}</b></span></div>
          <p className="muted">{pendingOrder ? '같은 주문을 다시 보내요. 앞선 요청이 접수되지 않았다면 이번에 접수될 수 있어요.' : '가상 자금으로 진행하는 모의 거래예요.'}</p>
        </div>
        <div className="modal-actions">
          <button className="button secondary" onClick={close} disabled={busy}>돌아가기</button>
          <button className={`button primary ${modal.order.side}`} disabled={busy} onClick={() => submitOrder(modal.order)}>
            {busy ? '처리 결과 확인 중…' : pendingOrder ? '같은 주문 다시 보내기' : `${modal.order.side === 'buy' ? '매수' : '매도'} 주문하기`}
          </button>
        </div>
      </>}
      {modal.type === 'cancel' && !cancelTarget && <div className="modal-body" role="alert">미체결 목록에서 주문을 확인할 수 없어요. 창을 닫고 주문 상태를 다시 확인해 주세요.</div>}
      {modal.type === 'cancel' && cancelTarget && <><div className="modal-body">
        <p className="modal-lead">{stockName(cancelTarget.stockId, cancelTarget.stockName)} 남은 {fmt(cancelTarget.remaining)}주 주문을 취소할까요?</p>
        <p className="muted">{canCancel(cancelTarget) ? '이미 체결된 거래는 유지되고, 남은 주문만 취소돼요.' : isOpen(cancelTarget) ? '주문을 시장에 반영하는 중이라 지금은 취소할 수 없어요. 잠시 후 다시 시도해 주세요.' : '이미 체결됐거나 종료된 주문이에요.'}</p>
      </div><div className="modal-actions"><button className="button secondary" onClick={close} disabled={busy}>돌아가기</button><button className="button primary" disabled={busy || !canCancel(cancelTarget)} onClick={() => cancelOrder(cancelTarget)}>{busy ? '취소 중…' : '주문 취소하기'}</button></div></>}
      {modal.type === 'company' && <><CompanyProfile stock={modal.stock}/><div className="modal-actions"><button className="button primary" onClick={close}>확인했어요</button></div></>}
      {modal.type === 'logout' && <><div className="modal-body"><p>현재 계정에서 로그아웃할까요? 미체결 주문은 시장에 유지돼요.</p></div><div className="modal-actions"><button className="button secondary" onClick={close} disabled={busy}>돌아가기</button><button className="button primary" disabled={busy} onClick={async () => { setBusy(true); try { await onLogout(); } finally { setBusy(false); } }}>로그아웃</button></div></>}
      {modal.type === 'guide' && <><div className="modal-body"><div className="guide-steps"><div><b>01</b><span><strong>시장을 읽어보세요</strong>가상 기업의 차트와 현재가를 살펴보세요. 체결이 일어나면 실시간으로 갱신돼요.</span></div><div><b>02</b><span><strong>나의 판단으로 주문하세요</strong>원하는 가격과 수량으로 지정가 주문을 넣어요. 체결되지 않은 수량은 장이 끝나면 자동으로 취소돼요.</span></div><div><b>03</b><span><strong>자산과 성과를 기록하세요</strong>내 자산 화면에서 총자산·보유 종목·일별 추이를 확인해요. 투자 대회에서 다른 투자자와 수익률을 비교해 보세요.</span></div></div><p className="guide-note">실제 주식이나 현금을 거래하지 않아요. 가격은 서버의 주문 체결 결과로 결정돼요.</p></div><div className="modal-actions"><button className="button primary" onClick={close}>이해했어요</button></div></>}
    </Modal>}
  </>;
}

export default function App() {
  const [session, setSession] = useState(null), [loginError, setLoginError] = useState('');
  const [restoring, setRestoring] = useState(() => Boolean(readSession()));
  const activeSession = useRef(null);
  const endSession = useCallback((message = '') => {
    try { sessionStore?.removeItem(SESSION_KEY); } catch { /* 무시 */ }
    activeSession.current = null;
    setRestoring(false); setSession(null); setLoginError(message);
  }, []);
  const startSession = useCallback(next => {
    if (!isCurrentSession(next)) throw sessionChanged();
    try { sessionStore?.setItem(SESSION_KEY, JSON.stringify(next)); } catch { /* 무시 */ }
    activeSession.current = next;
    setRestoring(false); setLoginError(''); setSession(next);
  }, []);

  useEffect(() => {
    let mounted = true;
    const unsubscribe = sessionSync.subscribe(() => {
      if (activeSession.current && !isCurrentSession(activeSession.current)) endSession(sessionChanged().message);
    });
    const saved = readSession();
    async function restore() {
      try {
        if (!isCurrentSession(saved)) throw sessionChanged();
        const identity = await api.fetchSession(saved);
        if (mounted) startSession({...identity, revision: saved.revision});
      } catch (error) {
        if (mounted) endSession(error.message);
      }
    }
    if (saved) restore();
    return () => { mounted = false; unsubscribe(); };
  }, [endSession, startSession]);

  async function login(email, password) {
    await api.login(email, password);
    const revision = sessionSync.announce();
    const identity = await api.fetchSession({email});
    startSession({...identity, revision});
  }
  async function signup(account) {
    await api.signup(account);
    await login(account.email, account.password);
  }
  async function logout() {
    try {
      await api.logout(session);
      if (isCurrentSession(session)) sessionSync.announce();
    } catch { /* 이미 끊긴 세션이어도 화면은 로그아웃한다 */ }
    if (activeSession.current === session) endSession();
  }
  if (restoring) return <div className="loading-screen" role="status">로그인 상태를 확인하고 있어요.</div>;
  if (!session) return <Login onLogin={login} onSignup={signup} error={loginError} setError={setLoginError}/>;
  return <Market key={session.userId} session={session} onSessionLost={message => {
    if (activeSession.current === session) endSession(message);
  }} onLogout={logout}/>;
}
