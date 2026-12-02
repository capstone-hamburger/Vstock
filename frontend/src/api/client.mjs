// HTTP 공통 처리. 세션 쿠키(JSESSIONID)와 Spring Security CSRF 토큰을 다룬다.
//
// 흐름: GET /auth/csrf → {token, headerName} 을 받아 GET 이외 요청 헤더에 싣는다.
// 로그인·로그아웃하면 서버가 세션과 토큰을 바꾸므로 그 뒤에는 토큰을 다시 받아야 한다(clearCsrf).
// 토큰이 만료돼 403이 오면 한 번만 다시 받아 재시도한다.

export class ApiError extends Error {
  constructor(message, status = 0) {
    super(message);
    this.status = status;
  }
}

const statusMessages = {
  400: '요청 값을 확인해 주세요.',
  401: '로그인이 필요해요.',
  403: '요청 권한을 확인하지 못했어요. 다시 시도해 주세요.',
  404: '대상을 찾지 못했어요.',
  409: '지금 처리할 수 없는 요청이에요.',
  415: '요청 형식이 올바르지 않아요.',
};

export function createApiClient({fetcher = (...args) => fetch(...args), timeoutMs = 15000} = {}) {
  let csrf = null;

  async function fetchCsrf() {
    csrf = await request('/auth/csrf', {retryCsrf: false});
    if (!csrf || typeof csrf.token !== 'string' || typeof csrf.headerName !== 'string') {
      csrf = null;
      throw new ApiError('보안 토큰을 받지 못했어요. 잠시 후 다시 시도해 주세요.');
    }
    return csrf;
  }

  async function request(path, {method = 'GET', json, form, retryCsrf = true} = {}) {
    const mutating = method !== 'GET';
    if (mutating && !csrf) await fetchCsrf();
    const headers = {Accept: 'application/json'};
    let body;
    if (json !== undefined) { headers['Content-Type'] = 'application/json'; body = JSON.stringify(json); }
    if (form !== undefined) { headers['Content-Type'] = 'application/x-www-form-urlencoded'; body = new URLSearchParams(form).toString(); }
    if (mutating) headers[csrf.headerName] = csrf.token;

    let response;
    try {
      response = await fetcher(path, {
        method, headers, body, credentials: 'same-origin', cache: 'no-store',
        signal: typeof AbortSignal?.timeout === 'function' ? AbortSignal.timeout(timeoutMs) : undefined,
      });
    } catch {
      throw new ApiError('서버와 연결하지 못했어요. 연결을 확인하고 다시 시도해 주세요.');
    }

    if (response.status === 403 && mutating && retryCsrf) {
      await fetchCsrf();
      return request(path, {method, json, form, retryCsrf: false});
    }

    const raw = await response.text();
    let data = null;
    if (raw) {
      try { data = JSON.parse(raw); } catch { data = null; }
    }
    if (!response.ok) {
      // ResponseStatusException은 기본 설정에서 message를 비워 보낸다. 상태 코드별 문구로 보완한다.
      const message = (data && typeof data.message === 'string' && data.message) || statusMessages[response.status]
        || `요청을 처리하지 못했어요. (${response.status})`;
      throw new ApiError(message, response.status);
    }
    return data;
  }

  return {
    request,
    fetchCsrf,
    clearCsrf() { csrf = null; },
  };
}
