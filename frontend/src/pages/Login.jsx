import React, {useState} from 'react';
import {Icon} from '../components/common.jsx';
import {pendingApis} from '../api/pending-apis.mjs';

/** 로그인 화면. 서버는 이메일·비밀번호를 URL 인코딩 폼으로 받는다(POST /auth/login). 회원가입 API는 아직 없다. */
export default function Login({onLogin, error, setError}) {
  const [mode, setMode] = useState('login'), [busy, setBusy] = useState(false);
  async function submit(event) {
    event.preventDefault(); if (busy) return;
    const {email, password} = Object.fromEntries(new FormData(event.currentTarget));
    setBusy(true); setError('');
    try { await onLogin(email, password); }
    catch (err) { setError(err.message); }
    finally { setBusy(false); }
  }
  return <div className="auth-page">
    <header className="auth-header"><a className="brandline" href="#exchange">V<span>stock</span></a><span className="pill">CAPSTONE DESIGN</span></header>
    <main className="auth-layout">
      <section className="auth-story"><div className="eyebrow">LEARN BY INVESTING</div><h1>첫 투자 연습,<br/><span>나의 판단으로.</span></h1><p>가상 기업과 투자자들이 만드는 시장에서<br/>뉴스를 읽고, 주문하고, 나만의 전략을 발견하세요.</p>
        <div className="auth-preview"><div><span className="stock-emblem">VS</span><span><b>나의 새로운 투자 계좌</b><small>가상 자금으로 시작하는 모의투자</small></span></div><strong>10,000,000<small>원</small></strong><svg viewBox="0 0 440 120" aria-hidden="true"><defs><linearGradient id="previewFill" x1="0" x2="0" y1="0" y2="1"><stop offset="0" stopColor="#3182f6" stopOpacity=".18"/><stop offset="1" stopColor="#3182f6" stopOpacity="0"/></linearGradient></defs><path d="M0 104 30 96 50 105 90 70 112 81 150 57 180 72 211 35 240 47 272 25 300 36 332 13 360 22 400 8 440 0V120H0Z" fill="url(#previewFill)"/><path d="M0 104 30 96 50 105 90 70 112 81 150 57 180 72 211 35 240 47 272 25 300 36 332 13 360 22 400 8 440 0" fill="none" stroke="#3182f6" strokeWidth="3"/></svg><small className="auth-illustration-label">서비스 안내용 이미지 · 실제 수익률 아님</small></div>
        <div className="auth-benefits"><span><Icon name="check" size={16}/> 내 주문이 반영되는 시장</span><span><Icon name="check" size={16}/> 기간별 투자 대회</span></div>
      </section>
      <section className="auth-card"><span className="eyebrow">WELCOME TO VSTOCK</span>
        <h2>{mode === 'login' ? '반가워요, 투자자님' : '새로운 투자를 시작해요'}</h2>
        <p>{mode === 'login' ? '로그인하고 나의 시장을 이어가세요.' : '회원가입은 서버 준비 후 열려요.'}</p>
        <div className="auth-tabs"><button className={mode === 'login' ? 'active' : ''} onClick={() => { setMode('login'); setError(''); }} disabled={busy}>로그인</button><button className={mode === 'register' ? 'active' : ''} onClick={() => { setMode('register'); setError(''); }} disabled={busy}>회원가입</button></div>
        {mode === 'login' ? <form onSubmit={submit}>
          <label className="form-field"><span>이메일</span><div className="input-shell"><input name="email" type="email" autoComplete="username" required maxLength="255" placeholder="you@example.com" disabled={busy}/></div></label>
          <label className="form-field"><span>비밀번호</span><div className="input-shell"><input name="password" type="password" autoComplete="current-password" required maxLength="72" placeholder="비밀번호를 입력해 주세요" disabled={busy}/></div></label>
          {error && <div className="form-error" role="alert">{error}</div>}
          <button className="button primary auth-submit" disabled={busy}>{busy ? '연결하고 있어요…' : '로그인'}</button>
        </form> : <div className="form-error" role="status">회원가입 API(<code>{pendingApis.signup.method} {pendingApis.signup.path}</code>)가 아직 없어요. 지금은 관리자가 만든 계정으로 로그인해 주세요.</div>}
        <div className="auth-or"><span>또는</span></div>
        <a className="button secondary auth-submit" href="?presentation=1">발표용 화면 보기 (가상 데이터) <Icon name="arrow" size={16}/></a>
        <p className="auth-note">모든 가격과 자금은 교육용 가상 데이터예요.</p>
      </section>
    </main>
    <footer className="auth-footer">팀 hamburger · 금융 교육 및 모의투자 대회 플랫폼</footer>
  </div>;
}
