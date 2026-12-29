import React, {useEffect, useRef} from 'react';
import {createPortal} from 'react-dom';

const paths = {
  exchange: <path d="m3 15 5-5 4 3 7-9M14 4h5v5"/>,
  portfolio: <><path d="M12 3v9h9A9 9 0 1 1 12 3Z"/><path d="M16 3a9 9 0 0 1 5 5h-5Z"/></>,
  competitions: <path d="M7 3h10v5a5 5 0 0 1-10 0ZM7 5H3v2a4 4 0 0 0 5 4m9-6h4v2a4 4 0 0 1-5 4M12 13v5m-4 3h8m-6-3h4v3"/>,
  news: <><rect x="3" y="4" width="18" height="16" rx="2"/><path d="M7 8h4v4H7Zm8 0h2m-2 4h2M7 16h10"/></>,
  search: <><circle cx="10" cy="10" r="6"/><path d="m15 15 5 5"/></>,
  arrow: <path d="m5 15 10-10M5 5h10v10"/>,
  chevron: <path d="m9 5 7 7-7 7"/>, close: <path d="m6 6 12 12M18 6 6 18"/>, spark: <path d="m12 2 3 7 7 3-7 3-3 7-3 7-3-7-7-3 7-3Z"/>,
  clock: <><circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/></>, check: <path d="m5 12 4 4L19 6"/>,
  star: <path d="m12 3 2.8 5.7 6.2.9-4.5 4.4 1.1 6.2-5.6-3-5.6 3 1.1-6.2L3 9.6l6.2-.9Z"/>,
};

export function Icon({name, size = 20}) {
  return <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">{paths[name] || paths.spark}</svg>;
}

export function Emblem({stock, small = false}) {
  const label = stock ? (stock.symbol || stock.name || '?').slice(0, 2) : '?';
  return <span className={`stock-emblem ${small ? 'small' : ''}`} style={{'--stock-color': stock?.color || '#3182f6'}} aria-hidden="true">{label}</span>;
}

export function Empty({title, children}) {
  return <div className="empty-state"><Icon name="exchange" size={26}/><b>{title}</b>{children && <span>{children}</span>}</div>;
}

/** 백엔드 API가 아직 없는 기능의 준비 상태. apis는 pending-apis.mjs의 항목 배열. */
export function PendingFeature({title, apis = [], children}) {
  return <div className="empty-state pending-feature" role="status">
    <Icon name="clock" size={26}/>
    <b>{title}</b>
    <span>{children || '백엔드 API가 준비되면 이 화면에 실제 데이터가 표시돼요.'}</span>
    {!!apis.length && <ul className="pending-apis">{apis.map(api => <li key={api.path}><code>{api.method} {api.path}</code> {api.purpose}</li>)}</ul>}
  </div>;
}

/** 여는 동안 .app-shell을 inert로 막으므로, 창까지 막히지 않게 body 바로 아래에 그린다. */
export function Modal({title, children, onClose, busy}) {
  const ref = useRef(null), close = useRef(onClose);
  close.current = onClose;
  useEffect(() => {
    const previous = document.activeElement, shell = document.querySelector('.app-shell');
    document.body.style.overflow = 'hidden'; if (shell) shell.inert = true;
    ref.current.querySelector('input, button')?.focus();
    function key(event) {
      if (event.key === 'Escape') { event.preventDefault(); close.current(); }
      if (event.key !== 'Tab') return;
      const nodes = [...ref.current.querySelectorAll('button:not(:disabled), input:not(:disabled), a[href], select:not(:disabled)')].filter(n => n.offsetParent !== null);
      const first = nodes[0], last = nodes.at(-1);
      if (!first) { event.preventDefault(); return; }
      if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last.focus(); }
      else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first.focus(); }
    }
    document.addEventListener('keydown', key);
    return () => { document.body.style.overflow = ''; if (shell) shell.inert = false; document.removeEventListener('keydown', key); if (previous?.isConnected) previous.focus(); };
  }, []);
  return createPortal(<div className="modal-backdrop" onMouseDown={event => { if (event.target === event.currentTarget) onClose(); }}>
    <section ref={ref} className="modal" role="dialog" aria-modal="true" aria-labelledby="modal-title" aria-busy={busy}>
      <div className="modal-heading"><h2 id="modal-title">{title}</h2><button className="icon-button" onClick={onClose} disabled={busy} aria-label="닫기"><Icon name="close"/></button></div>
      {children}
    </section>
  </div>, document.body);
}
