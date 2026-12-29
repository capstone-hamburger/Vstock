import React, {useEffect, useState} from 'react';
import {Icon} from './common.jsx';
import {fmt, money} from '../lib/format.mjs';
import {TICK_SIZE, adjustOrderPrice, priceLimits, stepTick, validOrder} from '../lib/orders.mjs';

/**
 * 지정가 주문 입력. 주문 가격은 입력을 마치면(포커스를 벗어나거나 주문할 때) 입력한 금액 이하의 가장 가까운 호가로 맞추고,
 * 그날 상·하한가(기준가 ±30%)를 넘으면 상한가·하한가로 맞춘다. 서버도 같은 규칙으로 검사한다. 서버는 지정가(POST /orders의 price)만 받는다.
 * account(내 계좌)가 있으면 주문 가능 금액·예약금·매도 가능 수량을 표시한다. 최종 확인은 서버가 하고,
 * 부족하면 409로 거절한다. 계좌를 아직 받지 못했으면 확인 중으로 표시한다.
 */
export default function OrderForm({stock, price, setPrice, onOrder, disabled, presentation = false, account = null}) {
  const [side, setSide] = useState('buy'), [quantity, setQuantity] = useState('1');
  const [adjusted, setAdjusted] = useState(null);
  useEffect(() => { setQuantity('1'); setAdjusted(null); }, [stock.id]);
  const limits = priceLimits(stock.basePrice);
  const fitted = adjustOrderPrice(price, limits);
  const order = {stockId: stock.id, side, price: fitted.price ?? 0, quantity: Number(quantity)};
  // 입력값을 호가·상하한가에 맞춘다. 바뀌었으면 원래 값과 이유를 함께 알려 준다
  const snapPrice = () => {
    if (fitted.reason == null) return;
    setAdjusted({from: Number(price), to: fitted.price, reason: fitted.reason});
    setPrice(String(fitted.price));
  };
  const step = direction => {
    setAdjusted(null);
    setPrice(p => {
      const next = stepTick(p, direction);
      return String(limits ? Math.min(limits.upper, Math.max(limits.lower, next)) : next);
    });
  };
  const valid = validOrder(order);
  const sellable = account?.holdings.find(h => h.stockId === stock.id)?.available;
  const maxBuy = account && Number(price) > 0 ? Math.floor(account.availableCash / Number(price)) : 0;
  return <aside className="order-panel panel">
    <div className="panel-heading"><h2 className="panel-title">주문하기</h2><span className="pill subtle">수수료 0원</span></div>
    <div className="side-toggle">{['buy', 'sell'].map(value => <button key={value} className={side === value ? `active ${value}` : ''} onClick={() => setSide(value)} aria-pressed={side === value}>{value === 'buy' ? '매수' : '매도'}</button>)}</div>
    <form onSubmit={event => { event.preventDefault(); snapPrice(); if (!disabled && valid) onOrder(order); }}>
      <div className="order-type-tabs">
        <button type="button" className="active">지정가</button>
        <button type="button" disabled title="서버가 시장가 주문을 아직 지원하지 않아요.">시장가 · 준비 중</button>
      </div>
      <label className="form-field"><span className="label-row">주문 가격 <span>{limits ? `${fmt(limits.lower)}~${fmt(limits.upper)}원 · ` : ''}호가 {fmt(TICK_SIZE)}원</span></span><div className="input-shell"><input type="number" min={TICK_SIZE} step={TICK_SIZE} required value={price} onChange={event => { setAdjusted(null); setPrice(event.target.value); }} onBlur={snapPrice} aria-label="주문 가격"/><span>원</span><div className="stepper"><button type="button" onClick={() => step(1)} aria-label="가격 올리기">+</button><button type="button" onClick={() => step(-1)} aria-label="가격 내리기">−</button></div></div>{adjusted && <small className="price-adjusted" role="status">{adjusted.reason === 'upper' ? `오늘 상한가는 ${fmt(adjusted.to)}원이라 상한가로 맞췄어요`
        : adjusted.reason === 'lower' ? `오늘 하한가는 ${fmt(adjusted.to)}원이라 하한가로 맞췄어요`
        : `호가 단위에 맞춰 ${fmt(adjusted.from)}원 → ${fmt(adjusted.to)}원으로 바꿨어요`}</small>}</label>
      <label className="form-field"><span className="label-row">주문 수량 <span>{account ? side === 'sell' ? `매도 가능 ${fmt(sellable || 0)}주` : `최대 ${fmt(maxBuy)}주` : '잔고 확인 중'}</span></span><div className="input-shell"><input type="number" min="1" step="1" required value={quantity} onChange={event => setQuantity(event.target.value)} aria-label="주문 수량"/><span>주</span><div className="stepper"><button type="button" onClick={() => setQuantity(q => String(Math.max(1, Number(q) + 1)))} aria-label="수량 늘리기">+</button><button type="button" onClick={() => setQuantity(q => String(Math.max(1, Number(q) - 1)))} aria-label="수량 줄이기">−</button></div></div></label>
      <div className="order-cost"><span>예상 주문 금액</span><strong>{money(valid ? order.quantity * order.price : 0)}</strong></div>
      <button className={`submit-order ${side}`} disabled={disabled || !valid}>{stock.name} {side === 'buy' ? '매수' : '매도'} <Icon name="chevron" size={16}/></button>
      <div className="order-notice"><Icon name="clock" size={13}/>{presentation ? '발표용 화면 · 주문 실행 불가' : '맞는 상대 주문이 있으면 체결돼요. 남은 수량은 장이 끝나면 자동으로 취소돼요.'}</div>
    </form>
    <div className="wallet-summary">
      {account ? <>
        <span>주문 가능 금액<b>{money(account.availableCash)}</b></span>
        <span>예약 중인 금액<b>{money(account.reservedCash)}</b></span>
      </> : <>
        <span>주문 가능 금액<b className="muted">확인 중</b></span>
        <span>예약 중인 금액<b className="muted">확인 중</b></span>
      </>}
    </div>
  </aside>;
}
