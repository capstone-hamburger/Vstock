import React, {useCallback, useEffect, useRef, useState} from 'react';
import {Empty, Icon} from '../components/common.jsx';
import NewsDialog, {intensityLabel} from '../components/NewsDialog.jsx';
import {EVENT_SECTORS} from '../api/vstock.mjs';
import {serverDateTime} from '../lib/format.mjs';

const sectorNames = {FINANCE: '금융', IT: 'IT', MEDICAL: '의료'};
const sectorFilters = [{code: null, label: '전체'}, ...EVENT_SECTORS.map(code => ({code, label: sectorNames[code]}))];
const publishedDate = value => serverDateTime(value).slice(0, 5);

/** 섹터별 뉴스 목록. loaders.fetchNews({sector, page})의 페이지를 이어 붙인다. 섹터를 바꾸면 처음부터 다시 받는다. */
function useNewsList(loaders, sector) {
  const [state, setState] = useState({sector, items: [], page: 0, hasNext: false, loading: true, error: ''});
  const request = useRef(0);
  const load = useCallback((page, append) => {
    const id = ++request.current;
    setState(previous => ({...(previous.sector === sector ? previous : {items: [], page: 0, hasNext: false}), sector, loading: true, error: ''}));
    loaders.fetchNews({sector, page})
      .then(result => {
        if (id !== request.current) return;
        setState(previous => ({sector, items: append ? [...previous.items, ...result.items] : result.items, page, hasNext: result.hasNext, loading: false, error: ''}));
      })
      .catch(failure => { if (id === request.current) setState(previous => ({...previous, loading: false, error: failure.message})); });
  }, [loaders, sector]);
  useEffect(() => {
    load(0, false);
    return () => { request.current++; };
  }, [load]);
  const current = state.sector === sector ? state : {items: [], page: 0, hasNext: false, loading: true, error: ''};
  return {...current, more: () => load(current.page + 1, true), retry: () => load(0, false)};
}

function NewsMeta({news}) {
  return <span className="eyebrow">{[news.categoryLabel, news.sector, publishedDate(news.publishedAt)].join(' · ')}</span>;
}

function emptyMessage(list, sector) {
  if (list.loading) return {title: '뉴스를 불러오고 있어요.'};
  if (list.error) return {title: '뉴스를 불러오지 못했어요.', detail: list.error};
  return {title: '아직 공개된 뉴스가 없어요.', detail: sector
    ? '이 섹터에만 영향을 주는 뉴스가 아직 없어요. 시장 전체 뉴스는 전체에서 볼 수 있어요.'
    : '뉴스는 장이 열릴 때 공개돼요.'};
}

/** 시장 뉴스. loaders = {fetchNews({sector, page}), fetchNewsDetail(id)} (GET /events, /events/{id}). */
export default function News({loaders, onExchange}) {
  const [sector, setSector] = useState(null);
  const [opened, setOpened] = useState(null);
  const list = useNewsList(loaders, sector);
  const [featured, ...rest] = list.items;

  let content;
  if (!featured) {
    const message = emptyMessage(list, sector);
    content = <section className="panel"><Empty title={message.title}>{message.detail}</Empty>
      {list.error && <div style={{display: 'flex', justifyContent: 'center', paddingBottom: 24}}><button className="button" onClick={list.retry}>다시 시도</button></div>}
    </section>;
  } else {
    content = <>
      <button className="featured-news" onClick={() => setOpened(featured)}>
        <div className="featured-visual"><div className="editorial-grid"/><div className="editorial-chart"><Icon name="news" size={96}/></div><span className="visual-tag">LATEST · {featured.categoryLabel}</span></div>
        <div className="featured-content"><NewsMeta news={featured}/><h2>{featured.title}</h2><p>영향 크기 {intensityLabel(featured.intensity)} · 눌러서 본문을 읽어 보세요.</p><span>자세히 보기 <Icon name="chevron" size={15}/></span></div>
      </button>
      {!!rest.length && <div className="news-grid" style={{marginTop: 20}}>{rest.map((news, index) => <button key={news.id} className="news-card" onClick={() => setOpened(news)}>
        <div className={`news-card-art art-${index % 4}`}><Icon name="news" size={42}/><span>{news.categoryLabel}</span></div>
        <NewsMeta news={news}/><h3>{news.title}</h3><small><span>영향 {intensityLabel(news.intensity)}</span><span>읽기 →</span></small>
      </button>)}</div>}
      {list.error && <p className="form-error">{list.error}</p>}
      {list.hasNext && <div style={{display: 'flex', justifyContent: 'center', marginTop: 24}}><button className="button" disabled={list.loading} onClick={list.more}>{list.loading ? '불러오는 중' : '뉴스 더 보기'}</button></div>}
    </>;
  }

  return <div className="news-layout">
    <div>
      <div className="news-filters" style={{marginTop: 0}}>{sectorFilters.map(filter => <button key={filter.label} className={sector === filter.code ? 'active' : ''} aria-pressed={sector === filter.code} onClick={() => setSector(filter.code)}>{filter.label}</button>)}</div>
      {content}
    </div>
    <aside className="news-sidebar"><section className="news-method"><h3>같은 소식, 다른 판단</h3><p>공격형 · 안정형 · 추세추종형 투자자 봇은<br/>같은 뉴스에도 각자의 성향대로 반응해요.</p><button onClick={onExchange}>시장 움직임 보기 →</button></section></aside>
    {opened && <NewsDialog news={opened} loaders={loaders} onClose={() => setOpened(null)}/>}
  </div>;
}
