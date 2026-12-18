/**
 * export_ecdh.js —— 注入抖音网页，导出 web_protect 场景的 ECDH 派生密钥
 *
 * 用法（给改造浏览器 APK 的 AI）：
 *   页面加载前 CDP Page.addScriptToEvaluateOnNewDocument({source: 本文件内容})
 *   或者 webView.addDocumentStartJavaScript(本文件内容)
 *   回传通道：实现 window.DshBridge.post(jsonString)（@JavascriptInterface）
 *
 * 目标：拿到 window.securitySDK._ecdh_key（Uint8Array 32B），base64 后即 ecdhKeyB64。
 *       它是 HKDF(ECDH) 结果，ticket-guard 六头的 req_sign 就是用它对
 *       "ticket=...&path=...&timestamp=..." 做 HMAC-SHA256 的 key。
 *
 * 只导出，不发任何消息。
 */
(function () {
  'use strict';

  function b64(u8) {
    var s = '';
    for (var i = 0; i < u8.length; i++) s += String.fromCharCode(u8[i]);
    return btoa(s);
  }

  function send(payload) {
    var txt = JSON.stringify(payload);
    try {
      if (window.DshBridge && window.DshBridge.post) { window.DshBridge.post(txt); return; }
    } catch (e) {}
    try { window.postMessage('@@ECDH@@' + txt, '*'); } catch (e) {}
    console.log('@@ECDH@@' + txt);
  }

  function bytesOf(v) {
    if (!v) return null;
    if (v instanceof Uint8Array) return v;
    if (v.buffer && v.byteLength) return new Uint8Array(v.buffer, v.byteOffset, v.byteLength);
    if (Array.isArray(v)) return Uint8Array.from(v);
    if (typeof v === 'string') {
      try { return Uint8Array.from(atob(v), function (c) { return c.charCodeAt(0); }); }
      catch (e) { return null; }
    }
    return null;
  }

  // 路径 1：SDK 已初始化，直接读内部字段（最可靠）
  function tryDirect() {
    var sdk = window.securitySDK;
    if (!sdk) return null;
    var candidates = ['_ecdh_key', '_ecdhKey', 'ecdhKey', '_signDataKey'];
    for (var i = 0; i < candidates.length; i++) {
      var u = bytesOf(sdk[candidates[i]]);
      if (u && (u.length === 32 || u.length === 64)) return { key: b64(u), from: candidates[i] };
    }
    // cryptoSDK 里也可能挂着
    var cs = sdk.cryptoSDK;
    if (cs) {
      for (var j = 0; j < candidates.length; j++) {
        var w = bytesOf(cs[candidates[j]]);
        if (w && (w.length === 32 || w.length === 64)) return { key: b64(w), from: 'cryptoSDK.' + candidates[j] };
      }
    }
    return null;
  }

  // 路径 2：hook initECDHKey，等它算完那一刻抓 _ecdh_key
  function hookInit() {
    var sdk = window.securitySDK;
    if (!sdk || typeof sdk.initECDHKey !== 'function' || sdk.__ecdhHooked) return false;
    sdk.__ecdhHooked = true;
    var orig = sdk.initECDHKey;
    sdk.initECDHKey = function () {
      return orig.apply(this, arguments).then(function (r) {
        var u = bytesOf(window.securitySDK._ecdh_key);
        if (u) send({ ok: 1, ecdhKeyB64: b64(u), from: 'initECDHKey.hook',
                      path: '/passport/safe/get_identity_security_token/' });
        return r;
      });
    };
    return true;
  }

  // 路径 3：跨域存储 security-sdk/s_sdk_sign_data_key/web_protect
  // cookie __security_mc_1_s_sdk_sign_data_key_web_protect=<uuid> 是索引
  function tryStorage() {
    var idx = '';
    document.cookie.split(';').forEach(function (p) {
      p = p.trim();
      if (p.indexOf('__security_mc_1_s_sdk_sign_data_key_web_protect=') === 0)
        idx = p.split('=')[1];
    });
    var hits = [];
    try {
      for (var i = 0; i < localStorage.length; i++) {
        var k = localStorage.key(i), v = localStorage.getItem(k) || '';
        if ((k + v).indexOf('ecdh') >= 0 || (idx && (k + v).indexOf(idx) >= 0))
          hits.push({ k: k, v: v.slice(0, 4000) });
      }
    } catch (e) {}
    return { idx: idx, hits: hits };
  }

  function run() {
    var r = tryDirect();
    if (r) {
      send({ ok: 1, ecdhKeyB64: r.key, from: r.from,
             path: '/passport/safe/get_identity_security_token/' });
      return;
    }
    hookInit();
    send({ ok: 0, stage: 'no-direct-key', storage: tryStorage(),
           hint: 'hook 已装，等待 initECDHKey 触发；或手工从 storage.hits 找 ecdh_key' });
  }

  // 页面 ready 后执行；SDK 懒加载，重试几次
  var n = 0;
  var t = setInterval(function () {
    n++;
    if (window.securitySDK || n > 20) { clearInterval(t); run(); }
  }, 500);
})();
