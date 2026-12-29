import React, {useEffect, useRef, useState} from 'react';
import {Icon} from './common.jsx';
import {serverDateTime} from '../lib/format.mjs';

/**
 * 상단 알림 버튼. 읽지 않은 알림이 있으면 빨간 표시와 개수가 뜬다.
 * 누르면 최근 20개를 펼치고, 닫을 때 펼쳐 본 알림까지 지운다(onRead(가장 큰 ID)).
 */
export default function NotificationBell({state, onRead}) {
  const [open, setOpen] = useState(false);
  const [shown, setShown] = useState(null);
  const ref = useRef(null);
  const unread = state.unread;

  function close() {
    setOpen(false);
    if (shown != null) onRead(shown);
    setShown(null);
  }

  function toggle() {
    if (open) { close(); return; }
    setOpen(true);
    setShown(state.items.length ? Math.max(...state.items.map(item => item.id)) : null);
  }

  // 펼친 동안 새로 온 알림도 본 것으로 친다
  useEffect(() => {
    if (!open || !state.items.length) return;
    const newest = Math.max(...state.items.map(item => item.id));
    setShown(previous => previous == null || newest > previous ? newest : previous);
  }, [open, state.items]);

  useEffect(() => {
    if (!open) return;
    const outside = event => { if (!ref.current?.contains(event.target)) close(); };
    const key = event => { if (event.key === 'Escape') close(); };
    document.addEventListener('mousedown', outside);
    document.addEventListener('keydown', key);
    return () => { document.removeEventListener('mousedown', outside); document.removeEventListener('keydown', key); };
  });

  return <div className="notification-bell" ref={ref}>
    <button type="button" className={`icon-button bell-button ${unread ? 'has-unread' : ''}`} onClick={toggle}
      aria-expanded={open} aria-haspopup="dialog" aria-label={unread ? `알림 ${unread}개` : '알림'}>
      <Icon name="bell" size={20}/>
      {unread > 0 && <span className="bell-badge" aria-hidden="true">{unread > 99 ? '99+' : unread}</span>}
    </button>
    {open && <div className="notification-panel" role="dialog" aria-label="알림">
      <div className="notification-head"><b>알림</b><span>최근 {state.items.length}개 · 닫으면 읽음 처리돼요</span></div>
      {state.items.length ? <ul className="notification-list">
        {state.items.map(item => <li key={item.id} className={`notification-item ${item.type}`}>
          <a href={item.type === 'news' ? '#news' : '#exchange'} onClick={close}>
            <span className="notification-icon"><Icon name={item.type === 'news' ? 'news' : 'exchange'} size={16}/></span>
            <span className="notification-text"><b>{item.title}</b><span>{item.message}</span></span>
            <time>{serverDateTime(item.createdAt).slice(0, 11)}</time>
          </a>
        </li>)}
      </ul> : <p className="notification-empty">새 알림이 없어요. 뉴스가 공개되거나 내 주문이 체결되면 알려 드려요.</p>}
    </div>}
  </div>;
}
