import React, {useEffect, useState} from 'react';
import {Modal} from './common.jsx';
import {serverDateTime} from '../lib/format.mjs';

export const intensityLabel = value => ['', '작음', '보통', '보통', '큼', '매우 큼'][value] || '보통';

/** 뉴스 상세 창. 목록의 뉴스로 먼저 그리고, loaders.fetchNewsDetail(id)로 본문을 받아 채운다. 시장 뉴스·거래소 차트 공통. */
export default function NewsDialog({news, loaders, onClose}) {
  const [detail, setDetail] = useState({data: null, error: ''});
  useEffect(() => {
    let active = true;
    loaders.fetchNewsDetail(news.id)
      .then(data => { if (active) setDetail({data, error: ''}); })
      .catch(failure => { if (active) setDetail({data: null, error: failure.message}); });
    return () => { active = false; };
  }, [loaders, news.id]);
  const shown = detail.data || news;
  return <Modal title={shown.title} onClose={onClose}><div className="modal-body" style={{paddingBottom: 28}}>
    <div className="news-dialog-meta"><span className="pill">{shown.categoryLabel}</span><span className="pill subtle">{shown.sector}</span><span>{serverDateTime(shown.publishedAt)} 공개</span></div>
    {detail.error ? <p className="form-error">{detail.error}</p>
      : shown.body === null ? <p className="muted">본문을 불러오고 있어요.</p>
        : <p className="news-dialog-text">{shown.body}</p>}
    {detail.data && <div className="modal-summary">
      <span>영향 범위<b>{shown.sector}</b></span>
      <span>영향 크기<b>{intensityLabel(shown.intensity)} ({shown.intensity}/5)</b></span>
      <span>영향 기간<b>{shown.durationDays ? `${shown.durationDays}일` : '—'} · {shown.ongoing ? '진행 중' : '종료'}</b></span>
    </div>}
    <p className="muted">뉴스는 가격을 직접 바꾸지 않아요. 투자자 봇들이 각자의 성향대로 반응해 주문을 내고, 그 체결로 가격이 움직여요.</p>
  </div></Modal>;
}
