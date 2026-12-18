/**
 * export_token.js —— document-start 注入，钩住 fetch / XHR，
 * 截获 SDK 已经签好名的 get_identity_security_token 请求（现成的，不主动发）。
 *
 * 回传：window.DshBridge.post(JSON.stringify(obj))
 *   {ok:1, kind:"identity", url, headers:{六个 bd-ticket-guard-头}, token, raw}
 *
 * 只截获、只回传。不发消息、不点按钮、不触发任何请求。
 */
(function () {
  'use strict';

  if (window.__DSH_TOKEN_HOOKED__) return;
  window.__DSH_TOKEN_HOOKED__ = true;

  var MARK = 'get_identity_security_token';
  var WANTED = [
    'bd-ticket-guard-ree-public-key',
    'bd-ticket-guard-version',
    'bd-ticket-guard-web-version',
    'bd-ticket-guard-web-sign-type',
    'bd-ticket-guard-iteration-version',
    'bd-ticket-guard-client-data'
  ];

  var sent = 0;

  function send(obj) {
    var s;
    try { s = JSON.stringify(obj); } catch (e) { return; }
    // 结果缓存到全局，即使 document-start 时 DshBridge 还没绑定也不丢
    try { window.__DSH_TOKEN_RESULT__ = obj; } catch (e) {}
    if (postNow(s)) return;
    // 桥还没就绪，最多重试 10 秒
    var tries = 0;
    var timer = setInterval(function () {
      if (postNow(s) || ++tries > 40) clearInterval(timer);
    }, 250);
    try { window.postMessage('@@TOKEN@@' + s, '*'); } catch (e) {}
    try { console.log('@@TOKEN@@' + s); } catch (e) {}
  }

  function postNow(s) {
    try {
      if (window.DshBridge && window.DshBridge.post) { window.DshBridge.post(s); return true; }
    } catch (e) {}
    return false;
  }

  function collectHeaders(a, b) {
    var out = {};
    function add(k, v) { out[String(k).toLowerCase()] = String(v); }
    function take(h) {
      if (!h) return;
      if (typeof h.forEach === 'function') {
        try { h.forEach(function (v, k) { add(k, v); }); return; } catch (e) {}
      }
      if (Array.isArray(h)) {
        h.forEach(function (p) { if (p && p.length >= 2) add(p[0], p[1]); });
        return;
      }
      if (typeof h === 'object') {
        Object.keys(h).forEach(function (k) { add(k, h[k]); });
      }
    }
    take(a); take(b);
    return out;
  }

  function pick(all) {
    var out = {};
    WANTED.forEach(function (w) {
      var v = all[w];
      if (v != null) out[w] = v;
    });
    return out;
  }

  function findToken(o, depth) {
    if (!o || typeof o !== 'object' || depth > 8) return null;
    var keys = ['token', 'identity_token', 'identityToken', 'security_token',
                'access_token', 'data', 'result'];
    var i, k, r;
    for (i = 0; i < keys.length; i++) {
      k = keys[i];
      if (o[k] == null) continue;
      if (typeof o[k] === 'string') {
        if (o[k].length > 8) return o[k];
      } else if (typeof o[k] === 'object') {
        r = findToken(o[k], depth + 1);
        if (r) return r;
      }
    }
    for (k in o) {
      if (!Object.prototype.hasOwnProperty.call(o, k)) continue;
      if (typeof o[k] === 'object' && o[k]) {
        r = findToken(o[k], depth + 1);
        if (r) return r;
      }
    }
    return null;
  }

  function extract(txt) {
    if (!txt) return null;
    var obj = null;
    try { obj = JSON.parse(txt); } catch (e) {}
    if (obj) {
      var t = findToken(obj, 0);
      if (t) return t;
    }
    var m = /"(?:token|identity_token|identityToken|security_token|access_token)"\s*:\s*"([^"]{8,})"/.exec(txt);
    return m ? m[1] : null;
  }

  function emit(url, allHeaders, txt) {
    if (sent >= 5) return;
    var token = extract(txt);
    if (!txt && !token) return;
    var obj = {
      ok: 1,
      kind: 'identity',
      url: url,
      headers: pick(allHeaders),
      token: token,
      raw: String(txt || '').slice(0, 8000)
    };
    if (token) sent += 5; // 拿到真正 token 后不再重复回传
    else sent += 1;
    send(obj);
  }

  // ---------- hook fetch ----------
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
            if (c && typeof c.text === 'function') {
              return c.text().then(function (t) { emit(url, heads, t); });
            }
          }).catch(function () {});
        } catch (e) {}
      }
      return p;
    };
  }

  // ---------- hook XMLHttpRequest（改 prototype，SDK 再包装构造函数也覆盖不到我们）----------
  var XHR = window.XMLHttpRequest;
  if (XHR && XHR.prototype) {
    var proto = XHR.prototype;
    var origOpen = proto.open;
    var origSetRH = proto.setRequestHeader;
    var origSend = proto.send;

    proto.open = function (method, url) {
      this.__dshTokenUrl = (typeof url === 'string' && url.indexOf(MARK) >= 0) ? url : null;
      this.__dshTokenHeads = {};
      return origOpen.apply(this, arguments);
    };

    proto.setRequestHeader = function (k, v) {
      if (this.__dshTokenUrl && k != null) {
        this.__dshTokenHeads[String(k).toLowerCase()] = String(v);
      }
      return origSetRH.apply(this, arguments);
    };

    proto.send = function (body) {
      if (this.__dshTokenUrl) {
        var self = this;
        var fired = false;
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

  // ---------- 装好就回传确认信号：看到它才算注入成功 ----------
  setTimeout(function () {
    send({
      ok: 0,
      stage: 'hooked',
      fetchHooked: typeof window.fetch === 'function' && window.fetch !== origFetch,
      xhrHooked: !!(XHR && XHR.prototype && XHR.prototype.send !== undefined),
      sdkPresent: !!window.securitySDK,
      hint: 'hook 已装；在聊天页点开一个会话，SDK 调 get_identity_security_token 时自动回传 token'
    });
  }, 100);
})();
