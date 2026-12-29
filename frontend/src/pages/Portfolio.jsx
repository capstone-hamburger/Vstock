import React from 'react';
import {Emblem, Empty, Icon} from '../components/common.jsx';
import Orders from '../components/Orders.jsx';
import {fmt, money, pct, direction, kst} from '../lib/format.mjs';
import {equityGeometry, withToday} from '../lib/equity.mjs';

const CASH_COLOR = '#d1d6db';
const signed = value => `${value > 0 ? '+' : value < 0 ? '−' : ''}${fmt(Math.abs(value))}원`;

/** 일별 자산 추이. 폐장한 날의 기록에 오늘 실시간 총자산을 이어 그린다. */
function EquityHistory({history, error, account}) {
  const today = kst(Date.now()).date;
  const points = history ? withToday(history, today, account?.totalAsset) : [];
  const {line, area, min, max, coords} = equityGeometry(points);
  const first = points[0], last = points.at(-1);
  const delta = first && last ? last.totalAsset - first.totalAsset : 0;
  return <section className="panel equity-history" aria-label="자산 추이">
    <div className="panel-heading">
      <h2 className="panel-title">자산 추이</h2>
      <span className="muted">{points.length > 1 ? `최근 ${points.length}일 · ${signed(delta)}` : '최근 30일 · 매일 폐장 때 기록'}</span>
    </div>
    {error ? <Empty title="자산 기록을 불러오지 못했어요.">{error}</Empty>
      : !history ? <Empty title="자산 기록을 불러오고 있어요."/>
      : points.length < 2 ? <Empty title="아직 쌓인 기록이 없어요.">장이 닫힐 때마다 그날의 총자산이 기록되고, 이틀째부터 추이가 그려져요.</Empty>
      : <>
        <svg viewBox="0 0 600 180" preserveAspectRatio="none" role="img" aria-label={`총자산 ${money(first.totalAsset)}에서 ${money(last.totalAsset)}`}>
          <polygon points={area} fill={delta >= 0 ? '#fdeeee' : '#ebf3fe'}/>
          <polyline points={line} fill="none" stroke={delta >= 0 ? '#f04452' : '#3182f6'} strokeWidth="2.2" vectorEffect="non-scaling-stroke"/>
        </svg>
        <div className="account-detail-bottom equity-range">
          <span>{coords[0].date.slice(5).replace('-', '.')} {money(first.totalAsset)}</span>
          <span>최저 {money(min)} · 최고 {money(max)}</span>
          <span>오늘(실시간) {money(last.totalAsset)}</span>
        </div>
      </>}
  </section>;
}

/** 현금·종목별 비중. */
function Allocation({account, stocks}) {
  const parts = [{label: '현금', value: account.balance, color: CASH_COLOR},
    ...account.holdings.map(item => {
      const stock = stocks.find(s => s.id === item.stockId);
      return {label: stock?.name || item.stockName || `종목 ${item.stockId}`, value: item.valuation, color: stock?.color || '#3182f6'};
    })].filter(part => part.value > 0);
  const total = parts.reduce((sum, part) => sum + part.value, 0);
  let offset = 0;
  const gradient = total > 0 ? parts.map(part => {
    const start = offset; offset += part.value / total * 100;
    return `${part.color} ${start}% ${offset}%`;
  }).join(', ') : `${CASH_COLOR} 0 100%`;
  const stockShare = total > 0 ? (total - account.balance) / total * 100 : 0;
  return <section className="panel">
    <div className="panel-heading"><h2 className="panel-title">자산 구성</h2></div>
    <div className="allocation-content">
      <div className="donut" style={{background: `conic-gradient(${gradient})`}}><div><span>주식 비중</span><b>{Math.round(stockShare)}<small>%</small></b></div></div>
      <div className="allocation-legend">{parts.map(part => <div key={part.label}><i style={{background: part.color}}/>{part.label}<b>{(part.value / total * 100).toFixed(1)}%</b></div>)}</div>
    </div>
  </section>;
}

function AccountDetail({account}) {
  return <section className="panel account-detail">
    <div className="panel-heading"><h2 className="panel-title">계좌 상세</h2></div>
    <div className="detail-metric"><span>현금 잔고</span><b>{fmt(account.balance)}<small>원</small></b></div>
    <div className="detail-metric"><span>투자 원금</span><b>{fmt(account.investment)}<small>원</small></b></div>
    <div className="detail-metric"><span>평가 손익</span><b className={direction(account.profit)}>{signed(account.profit)}</b></div>
    <div className="account-detail-bottom"><span>미체결 매수 예약금 {money(account.reservedCash)}</span><span>평가액은 실시간 현재가 기준</span></div>
  </section>;
}

function Holdings({account, stocks, onSelect}) {
  if (!account.holdings.length) return <Empty title="보유한 종목이 없어요.">거래소에서 첫 주문을 넣어 보세요.</Empty>;
  return <div className="table-wrap"><table className="data-table">
    <thead><tr><th>종목</th><th>보유 / 매도 가능</th><th>평균 매입가</th><th>현재가</th><th>평가금액</th><th>평가 손익</th></tr></thead>
    <tbody>{account.holdings.map(item => {
      const stock = stocks.find(s => s.id === item.stockId), name = stock?.name || item.stockName || `종목 ${item.stockId}`;
      return <tr key={item.stockId}>
        <td><button className="table-stock" onClick={() => onSelect(item.stockId)}><Emblem stock={stock ?? {name}} small/><span><b>{name}</b><small>{stock?.symbol || `종목 ${item.stockId}`}</small></span></button></td>
        <td>{fmt(item.quantity)}주 / {fmt(item.available)}주</td>
        <td>{money(item.averagePrice)}</td>
        <td>{money(item.currentPrice)}</td>
        <td>{money(item.valuation)}</td>
        <td className={direction(item.profit)}>{signed(item.profit)}<small> ({pct(item.returnRate, item.profit)})</small></td>
      </tr>;
    })}</tbody>
  </table></div>;
}

/**
 * 내 자산: 계좌 요약 · 자산 추이 · 자산 구성 · 보유 종목 · 주문 내역.
 * account는 실시간 현재가로 다시 평가한 계좌(liveAccount), null이면 아직 받는 중이다.
 */
export default function Portfolio({stocks, account, accountError, equity, orders, history, onSelect, onCancel, disabled}) {
  const loading = !account;
  const value = amount => loading ? '—' : money(amount);
  return <>
    {accountError && !account && <section className="panel"><Empty title="계좌 정보를 불러오지 못했어요.">{accountError}</Empty></section>}
    <div className="balance-grid">
      <section className="balance-card primary"><span className="card-label">내 총자산 <Icon name="arrow" size={15}/></span><div className="balance-value">{value(account?.totalAsset)}</div><div className="balance-caption">{loading ? <span>계좌 확인 중</span> : <span className={direction(account.profit)}>{signed(account.profit)} ({pct(account.returnRate, account.profit)})</span>}</div><div className="balance-decoration"/></section>
      <section className="balance-card"><span className="card-label">주문 가능 금액 <span className="metric-icon">₩</span></span><div className="balance-value">{value(account?.availableCash)}</div><div className="balance-caption">예약금 <b>{value(account?.reservedCash)}</b></div></section>
      <section className="balance-card"><span className="card-label">보유 주식 평가액 <Icon name="portfolio" size={17}/></span><div className="balance-value">{value(account?.stockValuation)}</div><div className="balance-caption"><span>{loading ? '보유 종목 확인 중' : `보유 ${account.holdings.length}종목`}</span></div></section>
    </div>
    <EquityHistory history={equity.history} error={equity.error} account={account}/>
    {account && <div className="portfolio-grid"><Allocation account={account} stocks={stocks}/><AccountDetail account={account}/></div>}
    <section className="panel holdings-panel">
      <div className="panel-heading"><h2 className="panel-title">보유 종목</h2><button className="text-button" onClick={() => stocks[0] && onSelect(stocks[0].id)}>종목 더 보기 →</button></div>
      {account ? <Holdings account={account} stocks={stocks} onSelect={onSelect}/> : <Empty title={accountError ? '보유 종목을 불러오지 못했어요.' : '보유 종목을 불러오고 있어요.'}/>}
    </section>
    <Orders {...{orders, history, stocks, onSelect, onCancel, disabled}}/>
  </>;
}
