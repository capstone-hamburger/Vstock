import React, {useEffect, useState} from 'react';
import {Emblem, Icon} from '../components/common.jsx';
import CandleChart from '../components/CandleChart.jsx';
import NewsDialog from '../components/NewsDialog.jsx';
import OrderBook from '../components/OrderBook.jsx';
import OrderForm from '../components/OrderForm.jsx';
import Orders from '../components/Orders.jsx';
import {fmt, pct, change, direction, kst} from '../lib/format.mjs';
import {chartPeriods, chartTime} from '../lib/chart.mjs';

function readFavorites() {
  try { const saved = JSON.parse(localStorage.getItem('vstock-favorites')); return Array.isArray(saved) ? saved.filter(Number.isSafeInteger) : []; }
  catch { return []; }
}

/**
 * 거래 화면: 종목 선택 · 차트 · 호가창 · 주문 입력 · 주문 내역.
 * chart = {candles, loading, error}는 부모가 서버(또는 발표용 데이터)에서 받아 넘긴다.
 */
export default function Exchange({stocks, stockId, onSelect, chart, period, setPeriod, book, bookError = '', orders, history, onOrder, onCancel, onCompany, disabled, orderPending, account, streamReady, presentation = false, news = [], newsLoaders = null}) {
  const stock = stocks.find(s => s.id === stockId) || stocks[0];
  const [search, setSearch] = useState(''), [filter, setFilter] = useState('all'), [sector, setSector] = useState('all'), [favorites, setFavorites] = useState(readFavorites);
  const [showMA, setShowMA] = useState(true), [price, setPrice] = useState(stock.price), [openedNews, setOpenedNews] = useState(null);
  useEffect(() => { setPrice(stock.price); }, [stock.id]);
  const visible = stocks.filter(s => (filter === 'all' || favorites.includes(s.id)) && (sector === 'all' || sector === s.sector) && `${s.name} ${s.symbol || ''} ${s.sector}`.toLowerCase().includes(search.toLowerCase()));
  const last = chart.candles.at(-1);
  const chartDate = last ? kst(last.time * 1000).date : null, today = kst(Date.now()).date;
  function favorite() {
    const next = favorites.includes(stock.id) ? favorites.filter(id => id !== stock.id) : [...favorites, stock.id];
    setFavorites(next); try { localStorage.setItem('vstock-favorites', JSON.stringify(next)); } catch { /* 저장 실패 시 이번 화면에서만 유지 */ }
  }
  return <>
    <section className="market-picker panel" aria-label="종목 선택">
      <label className="search-box"><Icon name="search" size={16}/><input placeholder="종목명 검색" value={search} onChange={event => setSearch(event.target.value)} aria-label="종목 검색"/></label>
      <div className="watchlist-tabs">
        <button className={filter === 'all' ? 'active' : ''} aria-pressed={filter === 'all'} onClick={() => setFilter('all')}>전체</button>
        <button className={filter === 'favorites' ? 'active' : ''} aria-pressed={filter === 'favorites'} onClick={() => setFilter('favorites')}>관심</button>
      </div>
      <select className="market-picker-select" value={sector} onChange={event => setSector(event.target.value)} aria-label="종목 섹터 선택">
        <option value="all">전체 섹터</option>
        {[...new Set(stocks.map(s => s.sector))].map(value => <option key={value} value={value}>{value}</option>)}
      </select>
      <select className="market-picker-select market-symbol" value={visible.some(s => s.id === stock.id) ? stock.id : ''} onChange={event => onSelect(Number(event.target.value))} aria-label="거래 종목 선택" disabled={!visible.length}>
        <option value="" disabled>{visible.length ? '종목 선택' : '검색 결과 없음'}</option>
        {visible.map(s => <option key={s.id} value={s.id}>{s.name}{s.symbol ? ` (${s.symbol})` : ''}</option>)}
      </select>
    </section>
    <div className="exchange-grid">
      <section className="chart-panel panel">
        <div className="instrument-heading">
          <div className="instrument-name"><Emblem stock={stock}/><div>
            <div className="instrument-title"><h2>{stock.name}</h2><button className={`favorite-button ${favorites.includes(stock.id) ? 'active' : ''}`} onClick={favorite} aria-label={favorites.includes(stock.id) ? '관심종목 해제' : '관심종목 추가'} aria-pressed={favorites.includes(stock.id)}><Icon name="star" size={16}/></button></div>
            <span className="stock-meta">{stock.symbol || `종목 ${stock.id}`} <i>·</i> {stock.sector}<span className="pill">가상 기업</span><button className="text-button company-profile-link" onClick={() => onCompany(stock)} disabled={presentation} aria-label={`${stock.name} 기업 소개`}>기업 소개</button></span>
          </div></div>
          <div className="instrument-price"><strong>{fmt(stock.price)}<small>원</small></strong><span className={direction(change(stock))}>{change(stock) >= 0 ? '▲' : '▼'} {fmt(Math.abs(stock.price - stock.previousClose))} ({pct(change(stock))})</span></div>
        </div>
        <div className="chart-toolbar">
          <div className="period-tabs">{chartPeriods.map(([key, label]) => <button type="button" aria-pressed={key === period} className={key === period ? 'active' : ''} onClick={() => setPeriod(key)} key={key}>{label}</button>)}</div>
          <div className="chart-legend"><label><input type="checkbox" checked={showMA} onChange={event => setShowMA(event.target.checked)}/><i/>이동평균 9</label></div>
        </div>
        <div className="chart-session">
          <span>{chartDate ? `차트 기준 ${chartDate.replaceAll('-', '.')} · ${chartDate === today || presentation ? '최근' : '이전 거래일'}` : '체결 기록 없음'}</span>
          <span>{presentation ? '발표용 가상 데이터' : streamReady ? '실시간 연결됨' : '실시간 연결 확인 중'}{last && !presentation ? ` · 마지막 봉 ${chartTime(last, period, true)}` : ''}</span>
        </div>
        <CandleChart stock={stock} candles={chart.candles} period={period} showMA={showMA} loading={chart.loading} error={chart.error}
          news={news} onNews={newsLoaders ? setOpenedNews : undefined}/>
        {openedNews && newsLoaders && <NewsDialog news={openedNews} loaders={newsLoaders} onClose={() => setOpenedNews(null)}/>}
        <div className="instrument-stats">
          <span>전일 종가<b>{fmt(stock.previousClose)}</b></span>
          <span>당일 고가<b className={stock.session.traded ? 'up' : 'muted'}>{stock.session.high === null ? '—' : fmt(stock.session.high)}</b></span>
          <span>당일 저가<b className={stock.session.traded ? 'down' : 'muted'}>{stock.session.low === null ? '—' : fmt(stock.session.low)}</b></span>
          <span>당일 거래량<b>{fmt(stock.session.volume)}<small>주</small></b></span>
        </div>
      </section>
      <OrderBook stock={stock} book={book} error={bookError} onPick={setPrice} presentation={presentation}/>
      <OrderForm stock={stock} price={price} setPrice={setPrice} onOrder={onOrder} disabled={disabled || orderPending} presentation={presentation} account={account}/>
    </div>
    <Orders {...{orders, history, stocks, onSelect, onCancel, disabled, presentation}}/>
  </>;
}
