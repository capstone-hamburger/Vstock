import React from 'react';
import {Empty} from './common.jsx';
import {fmt, change, direction} from '../lib/format.mjs';

/**
 * 호가창. 회원·봇의 미체결 주문을 가격별로 합친 매도·매수 상위 5단계(GET /stocks/{id}/orderbook + orderbook:{id}).
 * book이 없으면 불러오는 중(error가 있으면 실패)으로 표시한다.
 */
export default function OrderBook({stock, book, error = '', onPick, presentation = false}) {
  const asks = book ? book.asks.slice(0, 5).reverse() : [], bids = book ? book.bids.slice(0, 5) : [];
  const maxDepth = Math.max(...asks.concat(bids).map(b => b.quantity), 1);
  return <section className="orderbook panel">
    <div className="panel-heading"><h2 className="panel-title">실시간 호가</h2><span className="live-tag">{presentation ? '예시 호가' : book ? <><i/> LIVE</> : error ? '연결 실패' : '불러오는 중'}</span></div>
    {!book ? <>
      <div className="book-current"><b className={direction(change(stock))}>{fmt(stock.price)}<small> 원</small></b><span>현재가</span></div>
      <Empty title={error ? '호가를 불러오지 못했어요.' : '호가를 불러오고 있어요.'}>{error || null}</Empty>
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
