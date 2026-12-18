import React, {useState} from 'react';
import Exchange from './pages/Exchange.jsx';
import Competitions from './pages/Competitions.jsx';
import MarketOverview from './pages/MarketOverview.jsx';
import {clockTime} from './lib/format.mjs';
import {createPresentationCompetitions, createPresentationState} from './presentation.mjs';

/** 발표용 화면(?presentation=1 | competitions | market-overview). 서버와 연결하지 않고 가상 데이터만 쓴다. */
export default function Presentation({page}) {
  const competition = page === 'competitions';
  const marketOverview = page === 'market-overview';
  const [state] = useState(() => competition
    ? {calendarDate: '2026-11-13', now: 14 * 3600, competitions: createPresentationCompetitions()}
    : createPresentationState(marketOverview));
  const [stockId, setStockId] = useState(state.stocks?.[0].id), [period, setPeriod] = useState('10m');
  const stock = state.stocks?.find(s => s.id === stockId);
  return <div className="app-shell presentation-shell">
    <header className="topbar">
      <span className="brandline">V<span>stock</span></span>
      <span className="pill presentation-badge" role="note">발표용 · 가상 데이터 · 실제 서버와 연결되지 않음</span>
    </header>
    <main className={`page-frame page-${page}`}>
      <div className="page-heading">
        <h1>{competition ? '투자 대회' : marketOverview ? '시장 개요' : '가상 주식시장'}</h1>
        <span className="market-status">{state.calendarDate.replaceAll('-', '.')} · {clockTime(state.now).slice(0, 5)} 기준</span>
      </div>
      {competition ? <Competitions competitions={state.competitions}/>
        : marketOverview ? <MarketOverview state={state}/>
        : <Exchange stocks={state.stocks} stockId={stockId} onSelect={setStockId} period={period} setPeriod={setPeriod}
            chart={{candles: stock.candles[period], loading: false, error: ''}} book={state.books[stockId]} orders={state.orders}
            account={state.account} onOrder={() => {}} onCancel={() => {}} onCompany={() => {}} disabled presentation/>}
    </main>
  </div>;
}
