import React from 'react';
import {PendingFeature} from './common.jsx';
import {fmt, change, direction} from '../lib/format.mjs';
import {pendingApis} from '../api/pending-apis.mjs';

/** 호가창. book이 없으면(서버가 아직 호가를 발행하지 않음) 준비 상태를 표시한다. */
export default function OrderBook({stock, book, onPick, presentation = false}) {
  const asks = book ? book.asks.slice(0, 5).reverse() : [], bids = book ? book.bids.slice(0, 5) : [];
  const maxDepth = Math.max(...asks.concat(bids).map(b => b.quantity), 1);
  return <section className="orderbook panel">
    <div className="panel-heading"><h2 className="panel-title">실시간 호가</h2><span className="live-tag">{presentation ? '예시 호가' : book ? <><i/> LIVE</> : '준비 중'}</span></div>
    {!book ? <>
      <div className="book-current"><b className={direction(change(stock))}>{fmt(stock.price)}<small> 원</small></b><span>현재가</span></div>
      <PendingFeature title="호가 데이터 준비 중" apis={[pendingApis.orderbook]}>체결 엔진이 호가를 내보내면 매수·매도 잔량이 표시돼요.</PendingFeature>
    </> : <>
      <div className="book-labels"><span>가격 (원)</span><span>수량 (주)</span></div>
      {[asks, bids].map((levels, index) => <React.Fragment key={index}>
        {index === 1 && <div className="book-current"><b className={direction(change(stock))}>{fmt(stock.price)}<small> 원</small></b><span>현재가</span></div>}
        <div className="book-side">
          {levels.map(level => <button className={`book-row ${index ? 'bid' : 'ask'}`} key={level.price} onClick={() => onPick(level.price)} aria-label={`호가 ${fmt(level.price)}원 선택`}><span className="book-price">{fmt(level.price)}</span><span className="book-depth"><i style={{width: `${level.quantity / maxDepth * 100}%`}}/><b>{fmt(level.quantity)}</b></span></button>)}
          {!levels.length && <p className="book-empty">{index ? '매수' : '매도'} 호가가 없어요</p>}
        </div>
      </React.Fragment>)}
    </>}
  </section>;
}
