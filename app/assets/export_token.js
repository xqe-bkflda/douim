/**
 * export_token.js —— document-start 注入，hook fetch / XHR，
 * 截获 SDK 已经签好名的 get_identity_security_token 请求（现成的，不主动发）。
 *
 * 关键：多次注入（document-start + onPageStarted + onPageFinished）。
 *   每次执行都重新尝试回传缓存结果，桥一旦就绪就立即送出。
 *   去重只管"hook 别装两遍"，不管"回传"。
 *
 * 回传：window.DshBridge.post(JSON.stringify(obj))
 *   ① {ok:0, stage:"hooked", ...}          —— 确认装上
 *   ② {ok:1, kind:"identity", url, headers, token, raw}
 */
(function () {
  'use strict';

  var MARK = 'get_identity_security_token';
  var WANTED = [
    'bd-ticket-guard-ree-public-key',
    'bd-ticket-guard-version',
    'bd-ticket-guard-web-version',
    'bd-ticket-guard-web-sign-type',
    'bd-ticket-guard-iteration-version',
    'bd-ticket-guard-client-data'
  ];

  // 全局缓存：hook 状态和抓到的结果，跨多次注入复用
  if (!window.__DSH_T__) window.__DSH_T__ = { hooked: false, status: null, result: null, sentStatus: 0, sentResult: 0 };
  var G = window.__DSH_T__;

  function postNow(s) {
    try {
      if (window.DshBridge && window.DshBridge.post) { window.DshBridge.post(s); return true; }
    } catch (e) {}
    return false;
  }

  /** 尽力回传：立即试 + 长重试（桥 late-bind 也能等到）+ 备用通道 */
  function send(obj, kind) {
    var s;
    try { s = JSON.stringify(obj); } catch (e) { return; }
    try { window.postMessage('@@TOKEN@@' + s, '*'); } catch (e) {}
    try { console.log('@@TOKEN@@' + s); } catch (e) {}
    if (postNow(s)) return;
    var tries = 0;
    var timer = setInterval(function () {
      if (postNow(s) || ++tries > 160) clearInterval(timer); // 最长 40 秒
    }, 250);
  }

  function sendStatus() {
    if (G.sentStatus > 0 && !G.status) return;
    if (G.sentStatus >= 2) return;
    if (!G.status) return;
    G.sentStatus++;
    send(G.status, 'status');
  }
  function sendResult() {
    if (!G.result || G.sentResult > 0) return;
    G.sentResult++;
    send(G.result, 'result');
  }

  function collectHeaders(a, b) {
    var out = {};
    function add(k, v) { out[String(k).toLowerCase()] = String(v); }
    function take(h) {
      if (!h) return;
      if (typeof h.forEach === 'function') {
        try { h.forEach(function (v, k) { add(k, v); }); return; } catch (e) {}
      }
      if (Array.isArray(h)) { h.forEach(function (p) { if (p && p.length >= 2) add(p[0], p[1]); }); return; }
      if (typeof h === 'object') { Object.keys(h).forEach(function (k) { add(k, h[k]); }); }
    }
    take(a); take(b);
    return out;
  }
  function pick(all) {
    var out = {};
    WANTED.forEach(function (w) { if (all[w] != null) out[w] = all[w]; });
    return out;
  }
  function findToken(o, depth) {
    if (!o || typeof o !== 'object' || depth > 8) return null;
    var keys = ['token', 'identity_token', 'identityToken', 'security_token', 'access_token', 'data', 'result'];
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i], r;
      if (o[k] == null) continue;
      if (typeof o[k] === 'string') { if (o[k].length > 8) return o[k]; }
      else if (typeof o[k] === 'object') { r = findToken(o[k], depth + 1); if (r) return r; }
    }
    for (var kk in o) {
      if (!Object.prototype.hasOwnProperty.call(o, kk)) continue;
      if (typeof o[kk] === 'object' && o[kk]) { var rr = findToken(o[kk], depth + 1); if (rr) return rr; }
    }
    return null;
  }
  function extract(txt) {
    if (!txt) return null;
    var obj = null;
    try { obj = JSON.parse(txt); } catch (e) {}
    if (obj) { var t = findToken(obj, 0); if (t) return t; }
    var m = /"(?:token|identity_token|identityToken|security_token|access_token)"\s*:\s*"([^"]{8,})"/.exec(txt);
    return m ? m[1] : null;
  }
  function emit(url, allHeaders, txt) {
    var token = extract(txt);
    if (!txt && !token) return;
    G.result = {
      ok: 1,
      kind: 'identity',
      url: url,
      headers: pick(allHeaders),
      token: token,
      raw: String(txt || '').slice(0, 8000)
    };
    sendResult();
  }

  // ---------- 装 hook（只装一次）----------
  if (!G.hooked) {
    G.hooked = true;

    var origFetch = window.fetch;
    if (typeof origFetch === 'function') {
      window.fetch = function (input, init) {
        var url = typeof input === 'string' ? input : (input && input.url) || '';
        var hit = url.indexOf(MARK) >= 0;
        var heads = {};
        if (hit) {
          heads = typeof input === 'string'
            ? collectHeaders(init && init.headers)
            : collectHeaders(input && input.headers, init && init.headers);
        }
        var p = origFetch.apply(this, arguments);
        if (hit) {
          try {
            Promise.resolve(p).then(function (resp) {
              var c = resp && resp.clone ? resp.clone() : resp;
              if (c && typeof c.text === 'function') return c.text().then(function (t) { emit(url, heads, t); });
            }).catch(function () {});
          } catch (e) {}
        }
        return p;
      };
    }

    var XHR = window.XMLHttpRequest;
    if (XHR && XHR.prototype) {
      var proto = XHR.prototype;
      var origOpen = proto.open, origSetRH = proto.setRequestHeader, origSend = proto.send;
      proto.open = function (method, url) {
        this.__dshTokenUrl = (typeof url === 'string' && url.indexOf(MARK) >= 0) ? url : null;
        this.__dshTokenHeads = {};
        return origOpen.apply(this, arguments);
      };
      proto.setRequestHeader = function (k, v) {
        if (this.__dshTokenUrl && k != null) this.__dshTokenHeads[String(k).toLowerCase()] = String(v);
        return origSetRH.apply(this, arguments);
      };
      proto.send = function (body) {
        if (this.__dshTokenUrl) {
          var self = this, fired = false;
          function grab() {
            if (fired) return;
            fired = true;
            var t = '';
            try { t = self.responseText || ''; } catch (e) {}
            emit(self.__dshTokenUrl, self.__dshTokenHeads || {}, t);
          }
          try { this.addEventListener('loadend', grab); } catch (e) { this.onloadend = grab; }
        }
        return origSend.apply(this, arguments);
      };
    }

    G.status = {
      ok: 0,
      stage: 'hooked',
      fetchHooked: typeof window.fetch === 'function' && window.fetch !== origFetch,
      xhrHooked: !!(XHR && XHR.prototype && XHR.prototype.send !== undefined),
      sdkPresent: !!window.securitySDK,
      hint: 'hook 已装；点开会话触发 get_identity_security_token'
    };
  }

  // 每次注入都尽力回传缓存（桥 late-bind 也能覆盖到）
  sendStatus();
  sendResult();
})();
