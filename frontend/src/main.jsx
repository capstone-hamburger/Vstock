import React from 'react';
import {createRoot} from 'react-dom/client';
import App from './App.jsx';
import Presentation from './Presentation.jsx';
import './styles.css';

// ?presentation=1 | competitions | market-overview 는 발표용 가상 데이터 화면이다.
const presentation = new URLSearchParams(window.location.search).get('presentation');
const page = presentation === '1' ? 'exchange' : presentation;
createRoot(document.getElementById('root')).render(['exchange', 'competitions', 'market-overview'].includes(page)
  ? <Presentation page={page}/> : <App/>);
