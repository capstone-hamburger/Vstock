import React from 'react';
import {Icon, PendingFeature} from '../components/common.jsx';
import Orders from '../components/Orders.jsx';
import {pendingApis} from '../api/pending-apis.mjs';

/**
 * 내 자산. 잔고·보유 종목·자산 기록 API가 아직 없어 원본의 카드 배치를 유지한 채 준비 상태를 표시한다.
 * 주문 내역은 서버 주문 목록(없으면 이 화면에서 받은 주문 응답)으로 보여 준다.
 */
export default function Portfolio({stocks, orders, history, onSelect, onCancel, disabled}) {
  return <>
    <div className="balance-grid">
      <section className="balance-card primary"><span className="card-label">내 총자산 <Icon name="arrow" size={15}/></span><div className="balance-value">—</div><div className="balance-caption"><span>계좌 API 준비 중</span></div><div className="balance-decoration"/></section>
      <section className="balance-card"><span className="card-label">주문 가능 금액 <span className="metric-icon">₩</span></span><div className="balance-value">—</div><div className="balance-caption">예약금 <b>—</b></div></section>
      <section className="balance-card"><span className="card-label">보유 주식 평가액 <Icon name="portfolio" size={17}/></span><div className="balance-value">—</div><div className="balance-caption"><span>보유 종목 API 준비 중</span></div></section>
    </div>
    <section className="panel holdings-panel">
      <div className="panel-heading"><h2 className="panel-title">보유 종목</h2><button className="text-button" onClick={() => stocks[0] && onSelect(stocks[0].id)}>종목 더 보기 →</button></div>
      <PendingFeature title="자산 정보 준비 중" apis={[pendingApis.account, pendingApis.holdings, pendingApis.equityHistory]}>
        서버의 회원 잔고(balance)와 보유 주식(user_stocks)을 내려주는 API가 생기면 자산 구성·평가손익·일별 기록이 표시돼요.
      </PendingFeature>
    </section>
    <Orders {...{orders, history, stocks, onSelect, onCancel, disabled}}/>
  </>;
}
