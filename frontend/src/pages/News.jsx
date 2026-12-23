import React from 'react';
import {PendingFeature} from '../components/common.jsx';
import {pendingApis} from '../api/pending-apis.mjs';

export default function News({onExchange}) {
  return <div className="news-layout">
    <section className="panel"><PendingFeature title="시장 뉴스 준비 중" apis={[pendingApis.news]}>뉴스 API가 생기면 섹터별 가상 뉴스가 이곳에 표시돼요.</PendingFeature></section>
    <aside className="news-sidebar"><section className="news-method"><h3>같은 소식, 다른 판단</h3><p>개인 · 기관 · 외국인 투자자는<br/>각자의 성향에 따라 다르게 반응해요.</p><button onClick={onExchange}>시장 움직임 보기 →</button></section></aside>
  </div>;
}
