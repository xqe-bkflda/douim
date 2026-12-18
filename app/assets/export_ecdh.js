/**
 * export_ecdh.js —— 注入抖音网页，导出 web_protect 场景的 ECDH 派生密钥
 *
 * 回传通道：window.DshBridge.post(jsonString)
 * 目标：拿到 32B 的 ECDH key（base64 后即 ecdhKeyB64）。
 *       ticket-guard 六头的 req_sign = HMAC-SHA256(ecdhKeyB64, "ticket=...&path=...&timestamp=...")
 *
 * 取 key 的三条路（按可靠度）：
 *   1) SDK 内存字段 securitySDK._ecdh_key
 *   2) hook signWithHmac 的第二实参 / initECDHKey 后的字段（运行时真正用的 key）
 *   3) 跨域存储 security-sdk/* 里翻 ecdh_key 明文（localStorage + IndexedDB）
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

  /** 从任意文本里捞 base64 形态的 ecdh key（32B → 44 字符） */
  function findKeyInText(s) {
    if (!s) return null;
    var pats = [
      /ecdh_key["' :=]+["']([A-Za-z0-9+/]{42,46}={0,2})["']/,
      /ecdhKey["' :=]+["']([A-Za-z0-9+/]{42,46}={0,2})["']/,
      /_ecdh_key["' :=]+["']([A-Za-z0-9+/]{42,46}={0,2})["']/,
      /signDataKey["' :=]+["']([A-Za-z0-9+/]{42,46}={0,2})["']/
    ];
    for (var i = 0; i < pats.length; i++) {
      var m = pats[i].exec(s);
      if (m) return m[1];
    }
    return null;
  }

  // 路径 1：SDK 已初始化，直接读内部字段
  function tryDirect() {
    var sdk = window.securitySDK;
    if (!sdk) return null;
    var candidates = ['_ecdh_key', '_ecdhKey', 'ecdhKey', '_signDataKey'];
    var scopes = [sdk, sdk.cryptoSDK, sdk.secureSDK];
    for (var k = 0; k < scopes.length; k++) {
      var sc = scopes[k];
      if (!sc) continue;
      for (var i = 0; i < candidates.length; i++) {
        var u = bytesOf(sc[candidates[i]]);
        if (u && (u.length === 32 || u.length === 64))
          return { key: b64(u), from: (k ? 'scope' + k + '.' : '') + candidates[i] };
      }
    }
    return null;
  }

  // 路径 2：hook 能拿到 32B key 的两个方法，算完那一刻抓
  // 前端实际调用：cryptoSDK.signWithHmac(ticketBytes, ecdhKey)
  function hookOne(obj, method, label) {
    if (!obj || typeof obj[method] !== 'function' || obj['__ecdhHooked_' + method]) return false;
    obj['__ecdhHooked_' + method] = true;
    var orig = obj[method], self = obj;
    obj[method] = function () {
      var ua = bytesOf(arguments[1]);
      if (ua && ua.length === 32) {
        send({ ok: 1, ecdhKeyB64: b64(ua), from: label + '.arg',
               path: '/passport/safe/get_identity_security_token/' });
      }
      var p = orig.apply(self, arguments);
      if (p && typeof p.then === 'function') {
        return p.then(function (r) {
          var uk = bytesOf(self._ecdh_key);
          if (uk) send({ ok: 1, ecdhKeyB64: b64(uk), from: label + '.field',
                         path: '/passport/safe/get_identity_security_token/' });
          return r;
        });
      }
      return p;
    };
    return true;
  }

  function hookInit() {
    var sdk = window.securitySDK;
    if (!sdk) return false;
    var a = hookOne(sdk, 'initECDHKey', 'initECDHKey');
    var b = hookOne(sdk.cryptoSDK, 'signWithHmac', 'signWithHmac');
    var c = hookOne(sdk.cryptoSDK, 'signWithHmacSync', 'signWithHmacSync');
    return a || b || c;
  }

  // 路径 3：跨域存储 —— localStorage + IndexedDB
  function dumpIDB(idxs) {
    return new Promise(function (resolve) {
      var out = [], found = null;
      try {
        if (!window.indexedDB || !indexedDB.databases) { resolve({ rows: out, key: null }); return; }
        indexedDB.databases().then(function (dbs) {
          var jobs = (dbs || []).filter(function (d) { return d.name; }).map(function (d) {
            return new Promise(function (r) {
              var q = indexedDB.open(d.name);
              q.onsuccess = function () {
                var db = q.result;
                var names = Array.prototype.slice.call(db.objectStoreNames || []);
                var tx = db.transaction(names, 'readonly');
                names.forEach(function (n) {
                  try {
                    var g = tx.objectStore(n).getAll();
                    g.onsuccess = function () {
                      (g.result || []).forEach(function (v) {
                        var s = '';
                        try { s = JSON.stringify(v) || String(v); } catch (e) { s = String(v); }
                        if (s.indexOf('ecdh') >= 0 || s.indexOf('security-sdk') >= 0 ||
                            s.indexOf('privateKey') >= 0 || (idxs.some(function (x) { return x && s.indexOf(x) >= 0; }))) {
                          out.push({ db: d.name, store: n, v: s.slice(0, 20000) });
                          if (!found) found = findKeyInText(s);
                        }
                      });
                    };
                  } catch (e) {}
                });
                tx.oncomplete = function () { db.close(); r(); };
                tx.onerror = function () { db.close(); r(); };
              };
              q.onerror = function () { r(); };
            });
          });
          Promise.all(jobs).then(function () { resolve({ rows: out, key: found }); },
                                 function () { resolve({ rows: out, key: found }); });
        }, function () { resolve({ rows: out, key: null }); });
      } catch (e) { resolve({ rows: out, key: null }); }
    });
  }

  function tryStorage() {
    var idx = '', idxs = [];
    document.cookie.split(';').forEach(function (p) {
      p = p.trim();
      var m = p.match(/^__security_mc_1_s_sdk_[^=]*=([^;]+)$/);
      if (m) { idxs.push(m[1]); if (!idx) idx = m[1]; }
      if (p.indexOf('__security_mc_1_s_sdk_sign_data_key_web_protect=') === 0)
        idx = p.split('=')[1];
    });
    var hits = [], key = null;
    try {
      for (var i = 0; i < localStorage.length; i++) {
        var k = localStorage.key(i), v = localStorage.getItem(k) || '';
        if ((k + v).indexOf('ecdh') >= 0 || (k + v).indexOf('security-sdk') >= 0 ||
            idxs.some(function (x) { return x && (k + v).indexOf(x) >= 0; })) {
          hits.push({ k: k, v: v.slice(0, 20000) });
          if (!key) key = findKeyInText(v);
        }
      }
    } catch (e) {}
    return dumpIDB(idxs).then(function (idb) {
      if (!key) key = idb.key;
      return { idx: idx, idxs: idxs, hits: hits, idb: idb.rows, key: key };
    });
  }

  function run() {
    var r = tryDirect();
    if (r) {
      send({ ok: 1, ecdhKeyB64: r.key, from: r.from,
             path: '/passport/safe/get_identity_security_token/' });
      return;
    }
    hookInit();
    Promise.resolve(tryStorage()).then(function (storage) {
      if (storage && storage.key) {
        send({ ok: 1, ecdhKeyB64: storage.key, from: 'storage.extract',
               path: '/passport/safe/get_identity_security_token/' });
        return;
      }
      send({ ok: 0, stage: 'no-direct-key', storage: storage,
             hint: 'hook 已装，等 signWithHmac 触发；或从 storage.hits/idb 找 ecdh_key' });
    });
  }

  var n = 0;
  var t = setInterval(function () {
    n++;
    if (window.securitySDK || n > 20) { clearInterval(t); run(); }
  }, 500);
})();
