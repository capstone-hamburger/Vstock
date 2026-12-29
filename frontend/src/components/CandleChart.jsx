import React, {useEffect, useRef, useState} from 'react';
import {Empty} from './common.jsx';
import {fmt, change} from '../lib/format.mjs';
import {chartTime, clusterMarkers, newsMarkers, periodLabel, spansDays} from '../lib/chart.mjs';

/**
 * SVG 캔들 차트. candles는 시간 오름차순, stock.price는 현재가 표시선에 쓴다.
 * news(화면용 뉴스 배열)가 있으면 공개된 봉 위에 표시하고, 누르면 onNews(뉴스)를 부른다.
 */
export default function CandleChart({stock, candles, period, showMA, loading = false, error = '', news = [], onNews}) {
  const [hover, setHover] = useState(null), [chartWidth, setChartWidth] = useState(830);
  const surface = useRef(null);
  const data = candles.slice(chartWidth < 480 ? -60 : -120);
  useEffect(() => {
    if (!surface.current) return;
    const observer = new ResizeObserver(([entry]) => setChartWidth(Math.max(260, Math.floor(entry.contentRect.width))));
    observer.observe(surface.current); return () => observer.disconnect();
  }, [data.length > 0]);
  useEffect(() => { setHover(null); }, [stock.id, period]);
  if (error) return <Empty title="차트를 불러오지 못했어요.">{error}</Empty>;
  if (!data.length) return loading
    ? <Empty title="차트를 불러오고 있어요."/>
    : <Empty title="아직 이 주기의 봉이 없어요.">체결이 일어나면 봉이 만들어져요.</Empty>;
  const W = chartWidth, H = 304, L = 16, R = 74, T = 20, B = 62, width = W - L - R, height = H - T - B;
  const values = data.flatMap(c => [c.high, c.low]).concat(stock.price), lo = Math.min(...values), hi = Math.max(...values), pad = Math.max((hi - lo) * .15, stock.price * .001), min = lo - pad, max = hi + pad, range = max - min;
  const y = v => T + (max - v) / range * height, dx = width / data.length, maxVolume = Math.max(...data.map(d => d.volume), 1), color = change(stock) >= 0 ? '#e85848' : '#4b83d7';
  const average = data.map((_, i) => { if (i < 8) return null; const tail = data.slice(i - 8, i + 1); return `${L + (i + .5) * dx},${y(tail.reduce((sum, c) => sum + c.close, 0) / tail.length)}`; }).filter(Boolean).join(' ');
  const candle = hover === null ? null : data[hover];
  const markers = newsMarkers(data, news, period);
  const hoveredNews = markers.find(marker => marker.index === hover)?.items ?? [];
  const openNews = items => onNews?.(items.at(-1));
  const ticks = [...new Set((W < 480 ? [0, .5, 1] : [0, .25, .5, .75, 1]).map(position => Math.floor(position * (data.length - 1))))];
  const axis = spansDays(data) ? 'axis' : false;
  return <div className="chart-surface" ref={surface}><svg viewBox={`0 0 ${W} ${H}`} role="img" aria-label={`${stock.name} ${periodLabel(period)}봉 가격과 거래량 캔들 차트`} preserveAspectRatio="none" onPointerLeave={() => setHover(null)} onPointerMove={event => { const rect = event.currentTarget.getBoundingClientRect(); setHover(Math.max(0, Math.min(data.length - 1, Math.floor(((event.clientX - rect.left) / rect.width * W - L) / dx)))); }}>
    {Array.from({length: 5}, (_, i) => <g key={i}><line x1={L} y1={T + i * height / 4} x2={W - R} y2={T + i * height / 4} stroke="#eef0f4"/><text x={W - R + 10} y={T + i * height / 4 + 4} fill="#9299a6" fontSize="10">{fmt(max - i * range / 4)}</text></g>)}
    {data.map((c, i) => { const x = L + (i + .5) * dx, bodyWidth = Math.max(2, Math.min(12, dx * .56)), col = c.close >= c.open ? '#e85848' : '#4b83d7'; return <g key={c.time} opacity={c.finalized === false ? .85 : 1}><line x1={x} x2={x} y1={y(c.high)} y2={y(c.low)} stroke={col} strokeWidth="1.15"/><rect x={x - bodyWidth / 2} y={y(Math.max(c.open, c.close))} width={bodyWidth} height={Math.max(1.2, Math.abs(y(c.open) - y(c.close)))} rx=".6" fill={col}/><rect x={x - bodyWidth / 2} y={H - 22 - c.volume / maxVolume * 28} width={bodyWidth} height={c.volume / maxVolume * 28} fill={col} opacity=".22"/></g>; })}
    {showMA && <polyline points={average} stroke="#eab258" fill="none" strokeWidth="1.4"/>}<line x1={L} x2={W - R} y1={y(stock.price)} y2={y(stock.price)} stroke={color} strokeWidth=".7" strokeDasharray="4 3"/><rect x={W - R + 2} y={y(stock.price) - 10} width="68" height="20" rx="3" fill={color}/><text x={W - R + 36} y={y(stock.price) + 4} textAnchor="middle" fill="white" fontSize="10">{fmt(stock.price)}</text>
    {ticks.map(index => <text key={index} x={L + (index + .5) * dx} y={H - 4} textAnchor={data.length === 1 ? 'middle' : index === 0 ? 'start' : index === data.length - 1 ? 'end' : 'middle'} fontSize="10" fill="#969da9">{chartTime(data[index], period, axis)}</text>)}
    {clusterMarkers(markers, dx).map(({index, indices, items}) => { const x = L + (index + .5) * dx; return <g key={`news-${index}`} className="chart-news-marker" role="button" tabIndex={0} aria-label={`뉴스 ${items.length}건: ${items.map(item => item.title).join(', ')}`} onClick={() => openNews(items)} onKeyDown={event => { if (event.key === 'Enter' || event.key === ' ') { event.preventDefault(); openNews(items); } }}>
      {indices.map(i => <line key={i} x1={L + (i + .5) * dx} x2={L + (i + .5) * dx} y1={T - 1} y2={T + height} stroke="#3182f6" strokeOpacity=".35" strokeDasharray="2 3"/>)}
      <circle cx={x} cy={11} r="8" fill="#3182f6"/><text x={x} y={14.5} textAnchor="middle" fontSize="9.5" fontWeight="700" fill="white">{items.length > 1 ? items.length : 'N'}</text>
    </g>; })}
    {candle && <line x1={L + (hover + .5) * dx} x2={L + (hover + .5) * dx} y1={T} y2={H - 16} stroke="#a9b0bb" strokeDasharray="3 3"/>}
  </svg>{candle && <div className="chart-tooltip" style={{left: hover > data.length / 2 ? '12px' : 'auto', right: hover <= data.length / 2 ? '80px' : 'auto'}}><b>{chartTime(candle, period, true)} · {periodLabel(period)}봉{candle.finalized === false ? ' · 진행 중' : ''}</b><span>시가 {fmt(candle.open)} · 고가 {fmt(candle.high)}</span><span>저가 {fmt(candle.low)} · 종가 {fmt(candle.close)}</span><span>거래량 {fmt(candle.volume)}주</span>{hoveredNews.map(item => <span key={item.id} className="chart-tooltip-news">뉴스 · {item.title}</span>)}</div>}</div>;
}
