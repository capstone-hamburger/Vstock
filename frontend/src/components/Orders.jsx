import React, {useState} from 'react';
import {Emblem, Empty, PendingFeature} from './common.jsx';
import {fmt, money} from '../lib/format.mjs';
import {isOpen, orderStatus} from '../lib/orders.mjs';
import {pendingApis} from '../api/pending-apis.mjs';

/**
 * 주문 내역. 서버에 주문 목록 API가 없어 이 브라우저에서 접수한 주문(접수·취소 응답)만 보여 준다.
 * 체결로 바뀐 상태는 주문 목록 API나 주문 알림 구독이 생기면 반영된다.
 */
export default function Orders({orders, stocks, onSelect, onCancel, disabled, presentation = false}) {
  const [tab, setTab] = useState(presentation ? 'all' : 'open');
  const open = orders.filter(isOpen), rows = tab === 'all' ? orders : open;
  return <section className="bottom-panel panel">
    <div className="tabbar">
      <button className={tab === 'open' ? 'active' : ''} onClick={() => setTab('open')}>미체결 <span>{open.length}</span></button>
      <button className={tab === 'all' ? 'active' : ''} onClick={() => setTab('all')}>전체 주문 내역</button>
    </div>
    {rows.length ? <div className="table-wrap"><table className="data-table"><thead><tr><th>종목</th><th>구분</th><th>주문 가격</th><th>주문 / 체결 수량</th><th>상태</th><th>관리</th></tr></thead><tbody>
      {rows.map(order => { const stock = stocks.find(s => s.id === order.stockId); return <tr key={order.id}>
        <td><button className="table-stock" onClick={() => onSelect(order.stockId)}><Emblem stock={stock} small/><span><b>{stock?.name || `종목 ${order.stockId}`}</b><small>주문 #{order.id}</small></span></button></td>
        <td className={order.side === 'buy' ? 'up' : 'down'}>{order.side === 'buy' ? '매수' : '매도'}</td>
        <td>{money(order.price)}<small className="order-lifetime">지정가 · 취소할 때까지</small></td>
        <td>{fmt(order.quantity)}주 <span className="muted">/ {fmt(order.filled)}주</span></td>
        <td><span className={`status-badge ${isOpen(order) ? 'pending' : ''}`}>{orderStatus(order)}</span></td>
        <td>{isOpen(order) && !presentation && <button className="text-button" onClick={() => onCancel(order)} disabled={disabled}>취소</button>}</td>
      </tr>; })}
    </tbody></table></div> : <Empty title={tab === 'open' ? '미체결 주문이 없어요' : '아직 주문 내역이 없어요'}>관심 있는 종목을 선택하고 첫 주문을 해보세요.</Empty>}
    {!presentation && <div className="history-actions">
      <PendingFeature title="체결 결과 자동 갱신 준비 중" apis={[pendingApis.orders, pendingApis.orderEvents]}>지금은 이 브라우저에서 접수·취소한 주문의 서버 응답만 표시해요.</PendingFeature>
    </div>}
  </section>;
}
