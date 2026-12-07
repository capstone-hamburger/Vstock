import React, {useEffect, useState} from 'react';
import {Emblem, Empty, Icon, PendingFeature} from './common.jsx';
import {fmt, money, serverDateTime} from '../lib/format.mjs';
import {canCancel, isOpen, orderStatus} from '../lib/orders.mjs';
import {pendingApis} from '../api/pending-apis.mjs';

/** 펼친 주문의 체결 목록. 체결 수량이 바뀌면 다시 받는다. */
function TradeRows({order, fetchTrades}) {
  const [result, setResult] = useState({loading: true, trades: [], error: ''});
  useEffect(() => {
    if (!order.filled) { setResult({loading: false, trades: [], error: ''}); return; }
    let active = true;
    setResult(previous => ({...previous, loading: true, error: ''}));
    fetchTrades(order.id)
      .then(trades => { if (active) setResult({loading: false, trades, error: ''}); })
      .catch(failure => {
        if (!active) return;
        const message = failure.status === 404 ? '체결 내역 조회 기능이 아직 준비되지 않았거나 주문을 찾지 못했어요.' : failure.message;
        setResult({loading: false, trades: [], error: message});
      });
    return () => { active = false; };
  }, [order.id, order.filled, fetchTrades]);
  const {loading, trades, error} = result;
  return <tr className="trade-row"><td colSpan={6}>
    <div className="trade-list" id={`order-trades-${order.id}`}>
      {loading && !trades.length ? <span className="muted">체결 내역을 불러오고 있어요.</span>
        : error ? <span className="form-error" role="alert">{error}</span>
        : !trades.length ? <span className="muted">아직 체결된 수량이 없어요.</span>
        : <ol aria-label={`주문 #${order.id} 체결 내역`}>
          <li className="trade-head" aria-hidden="true"><span>체결 시각</span><span>체결 가격</span><span>수량</span></li>
          {trades.map(trade => <li key={trade.id}><time dateTime={trade.executedAt}>{serverDateTime(trade.executedAt)}</time><b>{money(trade.price)}</b><span>{fmt(trade.quantity)}주</span></li>)}
        </ol>}
    </div>
  </td></tr>;
}

/**
 * 주문 내역. history가 있으면 서버 목록(GET /users/me/orders)을 미체결·전체로 나눠 보여 주고,
 * 없으면(서버가 아직 404, 발표용 화면) orders로 받은 주문만 보여 준다.
 */
export default function Orders({orders, history, stocks, onSelect, onCancel, disabled, presentation = false}) {
  const [tab, setTab] = useState(presentation ? 'all' : 'open');
  const [expanded, setExpanded] = useState(() => new Set());
  const feed = history ? history[tab] : null;
  const open = history ? history.open.orders.filter(isOpen) : orders.filter(isOpen);
  const rows = feed ? feed.orders : tab === 'all' ? orders : open;
  const openCount = history?.open.nextCursor != null ? `${open.length}+` : open.length;
  const loading = feed && feed.status === 'loading' && !feed.loaded;
  const error = feed?.error;

  function toggle(id) {
    setExpanded(current => {
      const next = new Set(current);
      if (!next.delete(id)) next.add(id);
      return next;
    });
  }

  return <section className="bottom-panel panel">
    <div className="tabbar">
      <button className={tab === 'open' ? 'active' : ''} onClick={() => setTab('open')}>미체결 <span>{openCount}</span></button>
      <button className={tab === 'all' ? 'active' : ''} onClick={() => setTab('all')}>전체 주문 내역</button>
    </div>
    {rows.length ? <div className="table-wrap"><table className="data-table orders-table"><thead><tr><th>종목</th><th>구분</th><th>주문 가격</th><th>주문 / 체결 / 잔량</th><th>상태</th><th>관리</th></tr></thead><tbody>
      {rows.map(order => {
        const stock = stocks.find(s => s.id === order.stockId), name = stock?.name || order.stockName || `종목 ${order.stockId}`;
        const isExpanded = Boolean(history) && expanded.has(order.id);
        return <React.Fragment key={order.id}>
          <tr className={`order-row ${history ? 'expandable' : ''} ${isExpanded ? 'expanded' : ''}`}
            onClick={history ? event => { if (!event.target.closest('button')) toggle(order.id); } : undefined}>
            <td><button className="table-stock" onClick={() => onSelect(order.stockId)}><Emblem stock={stock ?? {name}} small/><span><b>{name}</b><small>주문 #{order.id}</small></span></button></td>
            <td data-label="구분" className={order.side === 'buy' ? 'up' : 'down'}>{order.side === 'buy' ? '매수' : '매도'}</td>
            <td data-label="주문 가격">{money(order.price)}<small className="order-lifetime">지정가 · 취소할 때까지</small></td>
            <td data-label="주문 / 체결 / 잔량">{fmt(order.quantity)}주 <span className="muted">/ {fmt(order.filled)}주</span>
              <small className="order-remaining">잔량 {fmt(order.remaining)}주</small>
              {order.averagePrice != null && <small className="order-average">평균 {money(order.averagePrice)}</small>}</td>
            <td className="order-status"><span className={`status-badge ${isOpen(order) ? 'pending' : ''} ${order.status === 'REJECTED' ? 'rejected' : ''}`}>{orderStatus(order)}</span></td>
            <td className="order-actions">
              {history && <button className="text-button order-toggle" onClick={() => toggle(order.id)} aria-expanded={isExpanded} aria-controls={`order-trades-${order.id}`}>
                체결 내역<Icon name="chevron" size={14}/></button>}
              {isOpen(order) && !presentation && <button className="text-button" onClick={() => onCancel(order)} disabled={disabled || !canCancel(order)}
                title={canCancel(order) ? undefined : '주문을 시장에 반영하는 중이라 지금은 취소할 수 없어요.'}>취소</button>}
            </td>
          </tr>
          {isExpanded && <TradeRows order={order} fetchTrades={history.fetchTrades}/>}
        </React.Fragment>;
      })}
    </tbody></table></div>
      : loading ? <Empty title="주문 내역을 불러오고 있어요."/>
      : feed?.status === 'error' ? <Empty title="주문 내역을 불러오지 못했어요.">{error}</Empty>
      : <Empty title={tab === 'open' ? '미체결 주문이 없어요' : '아직 주문 내역이 없어요'}>관심 있는 종목을 선택하고 첫 주문을 해보세요.</Empty>}
    {history && (feed.nextCursor != null || error) && <div className="history-actions">
      {error && rows.length > 0 && <p role="alert">{error}</p>}
      {error && <button className="button secondary small" onClick={history.retry}>다시 불러오기</button>}
      {feed.nextCursor != null && <button className="button secondary small" onClick={() => feed.feed.loadMore()} disabled={feed.loadingMore}>{feed.loadingMore ? '불러오는 중…' : '더보기'}</button>}
    </div>}
    {!history && !presentation && <div className="history-actions">
      <PendingFeature title="주문 내역 조회 준비 중" apis={[pendingApis.orders, pendingApis.orderTrades]}>서버에서 주문 목록을 받지 못해 이 화면에서 접수·취소한 주문의 응답만 표시해요.</PendingFeature>
    </div>}
  </section>;
}
