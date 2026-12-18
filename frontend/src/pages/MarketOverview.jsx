import React from 'react';
import {change, clockTime, direction, fmt, money, pct} from '../lib/format.mjs';
import {Emblem} from '../components/common.jsx';

// 시장 개요. 모든 종목의 당일 1분봉이 같은 시각으로 정렬돼 있어야 지수를 그릴 수 있어 발표용 데이터에서만 쓴다.
function MarketIndex({stocks, now}) {
  const minutes = stocks.map(stock => stock.candles['1m']);
  const values = minutes[0].map((_, i) =>
    stocks.reduce((total, stock, s) => total + minutes[s][i].close / stock.previousClose, 0) * 1000 / stocks.length);
  const current = values.at(-1);
  const interval = 5;
  const min = Math.floor((Math.min(...values) - 1) / interval) * interval;
  const max = Math.ceil((Math.max(...values) + 1) / interval) * interval;
  const x = i => 18 + i / (values.length - 1) * 764;
  const y = value => 220 - (value - min) / (max - min) * 195;
  const line = values.map((value, i) => `${x(i).toFixed(1)},${y(value).toFixed(1)}`).join(' ');
  const ticks = Array.from({length: 5}, (_, i) => max - i * (max - min) / 4);
  const firstTime = (minutes[0][0].time + 9 * 3600) % 86400;
  const times = [firstTime, firstTime + 3600, firstTime + 7200, firstTime + 10800, firstTime + 14400, now];

  return <section className="panel market-index">
    <div className="panel-heading"><h2 className="panel-title">시장 지수</h2><span className="pill">당일</span></div>
    <div className="market-index-value">
      <div><span className="muted">VSTOCK 종합</span><strong>{current.toLocaleString('ko-KR', {minimumFractionDigits: 2, maximumFractionDigits: 2})}</strong></div>
      <b className={direction(current - 1000)}>{pct((current / 1000 - 1) * 100)}</b>
    </div>
    <svg viewBox="0 0 836 256" role="img" aria-label="VSTOCK 종합 시장 지수의 당일 추이">
      <defs><linearGradient id="market-index-fill" x2="0" y2="1">
        <stop stopColor="#3182f6" stopOpacity=".2"/><stop offset="1" stopColor="#3182f6" stopOpacity="0"/>
      </linearGradient></defs>
      {ticks.map(value => <g key={value}>
        <line x1="18" x2="782" y1={y(value)} y2={y(value)} stroke="#edf0f4"/>
        <text x="796" y={y(value) + 4}>{value.toFixed(1)}</text>
      </g>)}
      <polygon points={`18,220 ${line} 782,220`} fill="url(#market-index-fill)"/>
      <polyline points={line} fill="none" stroke="#3182f6" strokeWidth="2.4" strokeLinejoin="round" strokeLinecap="round"/>
      <circle cx={x(values.length - 1)} cy={y(current)} r="4" fill="#3182f6" stroke="white" strokeWidth="2"/>
      {times.map((time, i) => <text key={time} x={18 + i * 764 / (times.length - 1)} y="247"
        textAnchor={i === 0 ? 'start' : i === times.length - 1 ? 'end' : 'middle'}>{clockTime(time).slice(0, 5)}</text>)}
    </svg>
  </section>;
}

export default function MarketOverview({state}) {
  return <>
    <div className="market-overview-grid">
      <MarketIndex stocks={state.stocks} now={state.now}/>
      <section className="panel market-sectors">
        <div className="panel-heading"><h2 className="panel-title">섹터 현황</h2><span className="muted">전일 대비</span></div>
        <table className="data-table">
          <thead><tr><th scope="col">섹터</th><th scope="col">등락률</th></tr></thead>
          <tbody>{state.stocks.map(stock => <tr key={stock.id}>
            <td>{stock.sector}</td><td className={direction(change(stock))}><b>{pct(change(stock))}</b></td>
          </tr>)}</tbody>
        </table>
      </section>
    </div>
    <section className="panel market-overview-stocks">
      <div className="panel-heading"><h2 className="panel-title">종목 목록</h2><span className="muted">{state.stocks.length} 종목</span></div>
      <div className="table-wrap"><table className="data-table">
        <thead><tr>{['종목명', '섹터', '현재가', '등락률', '거래량'].map(label => <th scope="col" key={label}>{label}</th>)}</tr></thead>
        <tbody>{state.stocks.map(stock => <tr key={stock.id}>
          <td><span className="market-stock-name">
            <Emblem stock={stock} small/>
            <span><b>{stock.name}</b><small className="muted">{stock.symbol}</small></span>
          </span></td>
          <td>{stock.sector}</td><td><b>{money(stock.price)}</b></td>
          <td className={direction(change(stock))}><b>{pct(change(stock))}</b></td>
          <td>{fmt(stock.session.volume)}주</td>
        </tr>)}</tbody>
      </table></div>
    </section>
  </>;
}
