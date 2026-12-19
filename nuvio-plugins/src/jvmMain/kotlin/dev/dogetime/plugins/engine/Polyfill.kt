package dev.dogetime.plugins.engine

/**
 * The JavaScript environment plugins expect, written for dogetime (not taken from Nuvio).
 * Nuvio plugins are written for a React Native runtime, so they assume browser-style globals
 * (`fetch`, `URL`, timers, `atob`…) and `require('cheerio')` / `require('crypto-js')`.
 * The heavy work goes to Kotlin through the `__host_*` functions the bridges define.
 */
internal object Polyfill {
    val source: String = $$"""
'use strict';
var global = globalThis, window = globalThis, self = globalThis;

// ---- console ---------------------------------------------------------------------------------
(function () {
  function fmt(args) {
    var out = [];
    for (var i = 0; i < args.length; i++) {
      var a = args[i];
      if (typeof a === 'string') out.push(a);
      else if (a instanceof Error) out.push(a.message + (a.stack ? '\n' + a.stack : ''));
      else { try { out.push(JSON.stringify(a)); } catch (e) { out.push(String(a)); } }
    }
    return out.join(' ');
  }
  function make(level) { return function () { __host_log(level, fmt(arguments)); }; }
  globalThis.console = { log: make('log'), info: make('info'), warn: make('warn'), error: make('error'), debug: make('debug'), trace: make('debug') };
})();

// ---- timers ----------------------------------------------------------------------------------
(function () {
  var nextId = 1, live = {};
  function schedule(fn, ms, args, repeat) {
    var id = nextId++;
    live[id] = true;
    var delay = Math.max(0, Number(ms) || 0);
    function tick() {
      __host_sleep(delay).then(function () {
        if (!live[id]) return;
        if (!repeat) delete live[id];
        try { if (typeof fn === 'function') fn.apply(null, args); } catch (e) { console.error('timer error', e); }
        if (repeat && live[id]) tick();
      });
    }
    tick();
    return id;
  }
  globalThis.setTimeout = function (fn, ms) { return schedule(fn, ms, Array.prototype.slice.call(arguments, 2), false); };
  globalThis.setInterval = function (fn, ms) { return schedule(fn, Math.max(1, Number(ms) || 0), Array.prototype.slice.call(arguments, 2), true); };
  globalThis.clearTimeout = globalThis.clearInterval = function (id) { delete live[id]; };
  globalThis.setImmediate = function (fn) { return schedule(fn, 0, Array.prototype.slice.call(arguments, 1), false); };
  globalThis.queueMicrotask = function (fn) { Promise.resolve().then(fn); };
})();

// ---- bytes, UTF-8, base64 --------------------------------------------------------------------
var __b64chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
function __utf8Encode(str) {
  str = String(str);
  var out = [];
  for (var i = 0; i < str.length; i++) {
    var c = str.charCodeAt(i);
    if (c >= 0xd800 && c < 0xdc00 && i + 1 < str.length) {
      var d = str.charCodeAt(i + 1);
      if (d >= 0xdc00 && d < 0xe000) { c = 0x10000 + ((c - 0xd800) << 10) + (d - 0xdc00); i++; }
    }
    if (c < 0x80) out.push(c);
    else if (c < 0x800) out.push(0xc0 | (c >> 6), 0x80 | (c & 63));
    else if (c < 0x10000) out.push(0xe0 | (c >> 12), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63));
    else out.push(0xf0 | (c >> 18), 0x80 | ((c >> 12) & 63), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63));
  }
  return new Uint8Array(out);
}
function __utf8Decode(bytes) {
  var out = '', i = 0, n = bytes.length, chunk = [];
  while (i < n) {
    var b = bytes[i++], c;
    if (b < 0x80) c = b;
    else if (b >= 0xc0 && b < 0xe0 && i < n) c = ((b & 31) << 6) | (bytes[i++] & 63);
    else if (b >= 0xe0 && b < 0xf0 && i + 1 < n) { c = ((b & 15) << 12) | ((bytes[i] & 63) << 6) | (bytes[i + 1] & 63); i += 2; }
    else if (b >= 0xf0 && i + 2 < n) { c = ((b & 7) << 18) | ((bytes[i] & 63) << 12) | ((bytes[i + 1] & 63) << 6) | (bytes[i + 2] & 63); i += 3; }
    else c = 0xfffd;
    if (c > 0xffff) { c -= 0x10000; chunk.push(0xd800 + (c >> 10), 0xdc00 + (c & 1023)); } else chunk.push(c);
    if (chunk.length > 8192) { out += String.fromCharCode.apply(null, chunk); chunk = []; }
  }
  return out + String.fromCharCode.apply(null, chunk);
}
function __latin1Encode(str) { str = String(str); var b = new Uint8Array(str.length); for (var i = 0; i < str.length; i++) b[i] = str.charCodeAt(i) & 255; return b; }
function __latin1Decode(bytes) { var out = ''; for (var i = 0; i < bytes.length; i += 8192) out += String.fromCharCode.apply(null, Array.prototype.slice.call(bytes, i, i + 8192)); return out; }
function __b64Encode(bytes) {
  var out = '';
  for (var i = 0; i < bytes.length; i += 3) {
    var a = bytes[i], b = i + 1 < bytes.length ? bytes[i + 1] : 0, c = i + 2 < bytes.length ? bytes[i + 2] : 0;
    out += __b64chars[a >> 2] + __b64chars[((a & 3) << 4) | (b >> 4)];
    out += i + 1 < bytes.length ? __b64chars[((b & 15) << 2) | (c >> 6)] : '=';
    out += i + 2 < bytes.length ? __b64chars[c & 63] : '=';
  }
  return out;
}
function __b64Decode(str) {
  str = String(str).replace(/[\s=]/g, '').replace(/-/g, '+').replace(/_/g, '/');
  var out = new Uint8Array(Math.floor(str.length * 3 / 4)), o = 0, buf = 0, bits = 0;
  for (var i = 0; i < str.length; i++) {
    var v = __b64chars.indexOf(str[i]);
    if (v < 0) continue;
    buf = (buf << 6) | v; bits += 6;
    if (bits >= 8) { bits -= 8; out[o++] = (buf >> bits) & 255; }
  }
  return out.subarray(0, o);
}
function __hexEncode(bytes) { var s = ''; for (var i = 0; i < bytes.length; i++) s += (bytes[i] < 16 ? '0' : '') + bytes[i].toString(16); return s; }
function __hexDecode(hex) { hex = String(hex); var b = new Uint8Array(hex.length >> 1); for (var i = 0; i < b.length; i++) b[i] = parseInt(hex.substr(i * 2, 2), 16); return b; }
function __toBytes(data) {
  if (data == null) return new Uint8Array(0);
  if (data instanceof Uint8Array) return data;
  if (data instanceof ArrayBuffer) return new Uint8Array(data);
  if (ArrayBuffer.isView(data)) return new Uint8Array(data.buffer, data.byteOffset, data.byteLength);
  if (Array.isArray(data)) return new Uint8Array(data);
  return __utf8Encode(String(data));
}

globalThis.btoa = function (s) { return __b64Encode(__latin1Encode(s)); };
globalThis.atob = function (s) { return __latin1Decode(__b64Decode(s)); };
globalThis.TextEncoder = function TextEncoder() { this.encoding = 'utf-8'; };
TextEncoder.prototype.encode = function (s) { return __utf8Encode(s === undefined ? '' : s); };
globalThis.TextDecoder = function TextDecoder(label) { this.encoding = String(label || 'utf-8').toLowerCase(); };
TextDecoder.prototype.decode = function (data) {
  var b = __toBytes(data);
  return /latin1|iso-8859-1|ascii|windows-1252/.test(this.encoding) ? __latin1Decode(b) : __utf8Decode(b);
};

// A small Node `Buffer`: enough for Buffer.from(x, 'base64' | 'hex' | 'utf8').toString(...).
(function () {
  function decode(value, enc) {
    enc = String(enc || 'utf8').toLowerCase();
    if (enc === 'base64' || enc === 'base64url') return __b64Decode(value);
    if (enc === 'hex') return __hexDecode(value);
    if (enc === 'latin1' || enc === 'binary' || enc === 'ascii') return __latin1Encode(value);
    return __utf8Encode(value);
  }
  function wrap(bytes) { Object.setPrototypeOf(bytes, Buffer.prototype); return bytes; }
  function Buffer() { throw new Error('Use Buffer.from'); }
  Buffer.prototype = Object.create(Uint8Array.prototype);
  Buffer.from = function (value, enc) {
    if (typeof value === 'string') return wrap(new Uint8Array(decode(value, enc)));
    return wrap(new Uint8Array(__toBytes(value)));
  };
  Buffer.alloc = function (n) { return wrap(new Uint8Array(n)); };
  Buffer.isBuffer = function (b) { return b instanceof Buffer; };
  Buffer.byteLength = function (s, enc) { return typeof s === 'string' ? decode(s, enc).length : __toBytes(s).length; };
  Buffer.concat = function (list) {
    var total = 0; list.forEach(function (b) { total += b.length; });
    var out = new Uint8Array(total), o = 0;
    list.forEach(function (b) { out.set(b, o); o += b.length; });
    return wrap(out);
  };
  Buffer.prototype.toString = function (enc) {
    enc = String(enc || 'utf8').toLowerCase();
    if (enc === 'base64') return __b64Encode(this);
    if (enc === 'base64url') return __b64Encode(this).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
    if (enc === 'hex') return __hexEncode(this);
    if (enc === 'latin1' || enc === 'binary' || enc === 'ascii') return __latin1Decode(this);
    return __utf8Decode(this);
  };
  globalThis.Buffer = Buffer;
})();

// ---- URL and URLSearchParams -----------------------------------------------------------------
(function () {
  function enc(s) { return encodeURIComponent(s).replace(/%20/g, '+'); }
  function dec(s) { try { return decodeURIComponent(String(s).replace(/\+/g, ' ')); } catch (e) { return s; } }
  function URLSearchParams(init) {
    this._list = [];
    if (init == null) return;
    if (init instanceof URLSearchParams) { this._list = init._list.slice(); return; }
    if (typeof init === 'string') {
      var s = init.charAt(0) === '?' ? init.slice(1) : init;
      if (!s) return;
      var parts = s.split('&');
      for (var i = 0; i < parts.length; i++) {
        if (!parts[i]) continue;
        var eq = parts[i].indexOf('=');
        this._list.push(eq < 0 ? [dec(parts[i]), ''] : [dec(parts[i].slice(0, eq)), dec(parts[i].slice(eq + 1))]);
      }
      return;
    }
    if (Array.isArray(init)) { for (var j = 0; j < init.length; j++) this._list.push([String(init[j][0]), String(init[j][1])]); return; }
    for (var k in init) if (Object.prototype.hasOwnProperty.call(init, k)) this._list.push([k, String(init[k])]);
  }
  URLSearchParams.prototype = {
    append: function (k, v) { this._list.push([String(k), String(v)]); this._changed(); },
    set: function (k, v) {
      k = String(k); var found = false, out = [];
      for (var i = 0; i < this._list.length; i++) {
        if (this._list[i][0] !== k) out.push(this._list[i]);
        else if (!found) { out.push([k, String(v)]); found = true; }
      }
      if (!found) out.push([k, String(v)]);
      this._list = out; this._changed();
    },
    get: function (k) { for (var i = 0; i < this._list.length; i++) if (this._list[i][0] === String(k)) return this._list[i][1]; return null; },
    getAll: function (k) { return this._list.filter(function (p) { return p[0] === String(k); }).map(function (p) { return p[1]; }); },
    has: function (k) { return this.get(k) !== null; },
    delete: function (k) { this._list = this._list.filter(function (p) { return p[0] !== String(k); }); this._changed(); },
    sort: function () { this._list.sort(function (a, b) { return a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0; }); this._changed(); },
    forEach: function (fn, thisArg) { var l = this._list.slice(); for (var i = 0; i < l.length; i++) fn.call(thisArg, l[i][1], l[i][0], this); },
    keys: function () { return this._list.map(function (p) { return p[0]; })[Symbol.iterator](); },
    values: function () { return this._list.map(function (p) { return p[1]; })[Symbol.iterator](); },
    entries: function () { return this._list.map(function (p) { return [p[0], p[1]]; })[Symbol.iterator](); },
    toString: function () { return this._list.map(function (p) { return enc(p[0]) + '=' + enc(p[1]); }).join('&'); },
    _changed: function () { if (this._url) this._url._search = this._list.length ? '?' + this.toString() : ''; },
  };
  URLSearchParams.prototype[Symbol.iterator] = URLSearchParams.prototype.entries;
  Object.defineProperty(URLSearchParams.prototype, 'size', { get: function () { return this._list.length; } });

  function URL(url, base) {
    var raw = __host_url_parse(String(url), base == null ? '' : String(base && base.href ? base.href : base));
    var p = JSON.parse(raw);
    if (p.error) throw new TypeError('Invalid URL: ' + url);
    this.protocol = p.protocol; this.username = p.username; this.password = p.password;
    this.hostname = p.hostname; this.port = p.port; this.pathname = p.pathname; this.hash = p.hash;
    this._search = p.search;
    this.searchParams = new URLSearchParams(p.search);
    this.searchParams._url = this;
  }
  Object.defineProperties(URL.prototype, {
    search: {
      get: function () { return this._search; },
      set: function (v) { v = String(v); this._search = v && v.charAt(0) !== '?' ? '?' + v : v; this.searchParams = new URLSearchParams(this._search); this.searchParams._url = this; },
    },
    host: { get: function () { return this.hostname + (this.port ? ':' + this.port : ''); } },
    origin: { get: function () { return this.protocol + '//' + this.host; } },
    href: {
      get: function () {
        var auth = this.username ? this.username + (this.password ? ':' + this.password : '') + '@' : '';
        return this.protocol + '//' + auth + this.host + this.pathname + this._search + this.hash;
      },
    },
  });
  URL.prototype.toString = URL.prototype.toJSON = function () { return this.href; };
  URL.canParse = function (u, b) { try { new URL(u, b); return true; } catch (e) { return false; } };
  globalThis.URL = URL;
  globalThis.URLSearchParams = URLSearchParams;
})();

// ---- fetch -----------------------------------------------------------------------------------
(function () {
  function Headers(init) {
    this._map = {};
    if (!init) return;
    if (init instanceof Headers) { var self = this; init.forEach(function (v, k) { self.set(k, v); }); return; }
    if (Array.isArray(init)) { for (var i = 0; i < init.length; i++) this.append(init[i][0], init[i][1]); return; }
    for (var k in init) if (Object.prototype.hasOwnProperty.call(init, k) && init[k] != null) this.set(k, init[k]);
  }
  Headers.prototype = {
    get: function (k) { var v = this._map[String(k).toLowerCase()]; return v === undefined ? null : v; },
    set: function (k, v) { this._map[String(k).toLowerCase()] = String(v); },
    append: function (k, v) { k = String(k).toLowerCase(); this._map[k] = this._map[k] !== undefined ? this._map[k] + ', ' + v : String(v); },
    has: function (k) { return Object.prototype.hasOwnProperty.call(this._map, String(k).toLowerCase()); },
    delete: function (k) { delete this._map[String(k).toLowerCase()]; },
    forEach: function (fn, thisArg) { for (var k in this._map) fn.call(thisArg, this._map[k], k, this); },
    entries: function () { var m = this._map; return Object.keys(m).map(function (k) { return [k, m[k]]; })[Symbol.iterator](); },
    keys: function () { return Object.keys(this._map)[Symbol.iterator](); },
    values: function () { var m = this._map; return Object.keys(m).map(function (k) { return m[k]; })[Symbol.iterator](); },
    getSetCookie: function () { var v = this.get('set-cookie'); return v ? [v] : []; },
  };
  Headers.prototype[Symbol.iterator] = Headers.prototype.entries;

  function Response(body, init) {
    init = init || {};
    this.status = init.status === undefined ? 200 : init.status;
    this.statusText = init.statusText || '';
    this.ok = this.status >= 200 && this.status < 300;
    this.headers = init.headers instanceof Headers ? init.headers : new Headers(init.headers);
    this.url = init.url || '';
    this.redirected = !!init.redirected;
    this.type = 'basic';
    this._text = typeof body === 'string' ? body : body == null ? '' : null;
    this._bytes = body != null && typeof body !== 'string' ? __toBytes(body) : null;
    this._id = init._id;
    this.bodyUsed = false;
  }
  Response.prototype = {
    text: function () { this.bodyUsed = true; var t = this._text !== null ? this._text : __utf8Decode(this._bytes); return Promise.resolve(t); },
    json: function () { var self = this; return this.text().then(function (t) { return JSON.parse(t); }); },
    _rawBytes: function () {
      if (this._bytes === null) this._bytes = this._id !== undefined ? __b64Decode(__host_fetch_body(this._id)) : __utf8Encode(this._text);
      return this._bytes;
    },
    arrayBuffer: function () { this.bodyUsed = true; var b = this._rawBytes(); return Promise.resolve(b.buffer.slice(b.byteOffset, b.byteOffset + b.byteLength)); },
    bytes: function () { this.bodyUsed = true; return Promise.resolve(new Uint8Array(this._rawBytes())); },
    blob: function () { return this.arrayBuffer(); },
    clone: function () { var r = Object.create(Response.prototype); for (var k in this) if (Object.prototype.hasOwnProperty.call(this, k)) r[k] = this[k]; return r; },
  };

  // Like the DOMException browsers throw: code checks `err.name === 'AbortError'` / 'TimeoutError'.
  function abortError(name) {
    var e = new Error(name === 'TimeoutError' ? 'The operation timed out.' : 'The operation was aborted.');
    e.name = name;
    return e;
  }
  function AbortSignal() { this.aborted = false; this.reason = undefined; this._l = []; }
  AbortSignal.prototype.addEventListener = function (t, fn) { if (t === 'abort') this._l.push(fn); };
  AbortSignal.prototype.removeEventListener = function (t, fn) { this._l = this._l.filter(function (x) { return x !== fn; }); };
  AbortSignal.prototype.throwIfAborted = function () { if (this.aborted) throw this.reason; };
  AbortSignal.timeout = function (ms) { var c = new AbortController(); setTimeout(function () { c.abort(abortError('TimeoutError')); }, ms); return c.signal; };
  function AbortController() { this.signal = new AbortSignal(); }
  AbortController.prototype.abort = function (reason) {
    var s = this.signal;
    if (s.aborted) return;
    s.aborted = true; s.reason = reason || abortError('AbortError');
    if (typeof s.onabort === 'function') s.onabort();
    s._l.forEach(function (fn) { try { fn(); } catch (e) {} });
  };

  function bodyOf(body, headers) {
    if (body == null) return { kind: 'none', value: '' };
    if (typeof body === 'string') return { kind: 'text', value: body };
    if (body instanceof URLSearchParams) {
      if (!headers.has('content-type')) headers.set('content-type', 'application/x-www-form-urlencoded;charset=UTF-8');
      return { kind: 'text', value: body.toString() };
    }
    if (body instanceof ArrayBuffer || ArrayBuffer.isView(body)) return { kind: 'base64', value: __b64Encode(__toBytes(body)) };
    if (typeof body === 'object') {
      if (!headers.has('content-type')) headers.set('content-type', 'application/json');
      return { kind: 'text', value: JSON.stringify(body) };
    }
    return { kind: 'text', value: String(body) };
  }

  globalThis.fetch = function (input, options) {
    options = options || {};
    var url = typeof input === 'string' ? input : input instanceof URL ? input.href : input && input.url ? input.url : String(input);
    var headers = new Headers(options.headers || (input && input.headers));
    var method = String(options.method || (input && input.method) || 'GET').toUpperCase();
    var body = bodyOf(options.body, headers);
    var signal = options.signal;
    if (signal && signal.aborted) return Promise.reject(signal.reason || abortError('AbortError'));
    var request = __host_fetch(url, method, JSON.stringify(headers._map), body.kind, body.value, options.redirect === 'manual' ? 'manual' : 'follow')
      .then(function (raw) {
        var r = JSON.parse(raw);
        if (r.error) throw new TypeError('fetch failed: ' + r.error);
        return new Response(r.body, { status: r.status, statusText: r.statusText, headers: r.headers, url: r.url, redirected: r.redirected, _id: r.id });
      });
    if (!signal) return request;
    return new Promise(function (resolve, reject) {
      signal.addEventListener('abort', function () { reject(signal.reason || abortError('AbortError')); });
      request.then(resolve, reject);
    });
  };
  globalThis.Headers = Headers;
  globalThis.Response = Response;
  globalThis.AbortController = AbortController;
  globalThis.AbortSignal = AbortSignal;
})();

// ---- CryptoJS --------------------------------------------------------------------------------
var CryptoJS = (function () {
  function WordArray(words, sigBytes) { this.words = words || []; this.sigBytes = sigBytes != null ? sigBytes : this.words.length * 4; }
  WordArray.prototype = {
    toString: function (encoder) { return (encoder || Hex).stringify(this); },
    concat: function (other) { var a = toBytesWA(this), b = toBytesWA(other), c = new Uint8Array(a.length + b.length); c.set(a); c.set(b, a.length); var w = fromBytes(c); this.words = w.words; this.sigBytes = w.sigBytes; return this; },
    clamp: function () { var w = fromBytes(toBytesWA(this)); this.words = w.words; this.sigBytes = w.sigBytes; },
    clone: function () { return new WordArray(this.words.slice(), this.sigBytes); },
  };
  function fromBytes(bytes) {
    var words = [];
    for (var i = 0; i < bytes.length; i++) words[i >>> 2] |= bytes[i] << (24 - (i % 4) * 8);
    for (var j = 0; j < words.length; j++) words[j] = words[j] | 0;
    return new WordArray(words, bytes.length);
  }
  function toBytesWA(wa) {
    var out = new Uint8Array(wa.sigBytes);
    for (var i = 0; i < wa.sigBytes; i++) out[i] = (wa.words[i >>> 2] >>> (24 - (i % 4) * 8)) & 0xff;
    return out;
  }
  function isWA(v) { return v instanceof WordArray || (v && Array.isArray(v.words) && typeof v.sigBytes === 'number'); }
  function asWA(v) {
    if (isWA(v)) return v instanceof WordArray ? v : new WordArray(v.words, v.sigBytes);
    if (typeof v === 'string') return Utf8.parse(v);
    return fromBytes(__toBytes(v));
  }
  function bytesOf(v) { return toBytesWA(asWA(v)); }

  var Hex = { stringify: function (wa) { return __hexEncode(toBytesWA(wa)); }, parse: function (s) { return fromBytes(__hexDecode(s)); } };
  var Utf8 = { stringify: function (wa) { return __utf8Decode(toBytesWA(wa)); }, parse: function (s) { return fromBytes(__utf8Encode(s)); } };
  var Latin1 = { stringify: function (wa) { return __latin1Decode(toBytesWA(wa)); }, parse: function (s) { return fromBytes(__latin1Encode(s)); } };
  var Base64 = { stringify: function (wa) { return __b64Encode(toBytesWA(wa)); }, parse: function (s) { return fromBytes(__b64Decode(s)); } };
  var Base64url = {
    stringify: function (wa, urlSafe) { var s = __b64Encode(toBytesWA(wa)); return urlSafe === false ? s : s.replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, ''); },
    parse: function (s) { return fromBytes(__b64Decode(s)); },
  };
  var Utf16 = {
    stringify: function (wa) { var b = toBytesWA(wa), s = ''; for (var i = 0; i + 1 < b.length; i += 2) s += String.fromCharCode((b[i] << 8) | b[i + 1]); return s; },
    parse: function (s) { var b = new Uint8Array(s.length * 2); for (var i = 0; i < s.length; i++) { b[i * 2] = s.charCodeAt(i) >> 8; b[i * 2 + 1] = s.charCodeAt(i) & 255; } return fromBytes(b); },
  };

  function digestHex(alg, bytes) { return __host_digest(alg, __hexEncode(bytes)); }
  function hasher(alg) {
    var fn = function (message) { return Hex.parse(digestHex(alg, bytesOf(message))); };
    fn._alg = alg;
    fn.create = function () {
      var parts = [];
      return {
        update: function (m) { parts.push(bytesOf(m)); return this; },
        finalize: function (m) { if (m !== undefined) parts.push(bytesOf(m)); return Hex.parse(digestHex(alg, concatBytes(parts))); },
        reset: function () { parts = []; },
      };
    };
    return fn;
  }
  function concatBytes(list) {
    var n = 0; list.forEach(function (b) { n += b.length; });
    var out = new Uint8Array(n), o = 0;
    list.forEach(function (b) { out.set(b, o); o += b.length; });
    return out;
  }
  function hmac(alg) { return function (message, key) { return Hex.parse(__host_hmac(alg, __hexEncode(bytesOf(key)), __hexEncode(bytesOf(message)))); }; }

  var MD5 = hasher('MD5'), SHA1 = hasher('SHA-1'), SHA224 = hasher('SHA-224'), SHA256 = hasher('SHA-256'), SHA384 = hasher('SHA-384'), SHA512 = hasher('SHA-512');

  function PBKDF2(password, salt, cfg) {
    cfg = cfg || {};
    var alg = cfg.hasher && cfg.hasher._alg ? cfg.hasher._alg : 'SHA-256';
    var keyBytes = (cfg.keySize || 4) * 4;
    var iterations = cfg.iterations || 250000;
    return Hex.parse(__host_pbkdf2(alg, __hexEncode(bytesOf(password)), __hexEncode(bytesOf(salt)), iterations, keyBytes));
  }

  // Padding is done here, exactly as CryptoJS does it; the AES bridge always runs without padding.
  var pad = {
    Pkcs7: {
      pad: function (b) { var n = 16 - (b.length % 16), out = new Uint8Array(b.length + n); out.set(b); out.fill(n, b.length); return out; },
      unpad: function (b) { var n = b.length ? b[b.length - 1] : 0; return n > 0 && n <= 16 ? b.subarray(0, b.length - n) : b; },
    },
    NoPadding: { pad: function (b) { return b; }, unpad: function (b) { return b; } },
    ZeroPadding: {
      pad: function (b) { var n = (16 - (b.length % 16)) % 16, out = new Uint8Array(b.length + n); out.set(b); return out; },
      unpad: function (b) { var e = b.length; while (e > 0 && b[e - 1] === 0) e--; return b.subarray(0, e); },
    },
    AnsiX923: {
      pad: function (b) { var n = 16 - (b.length % 16), out = new Uint8Array(b.length + n); out.set(b); out[out.length - 1] = n; return out; },
      unpad: function (b) { return b.subarray(0, b.length - b[b.length - 1]); },
    },
    Iso10126: {
      pad: function (b) { var n = 16 - (b.length % 16), out = new Uint8Array(b.length + n); out.set(b); out.set(__hexDecode(__host_random(n - 1)), b.length); out[out.length - 1] = n; return out; },
      unpad: function (b) { return b.subarray(0, b.length - b[b.length - 1]); },
    },
  };
  pad.Iso97971 = {
    pad: function (b) { var c = new Uint8Array(b.length + 1); c.set(b); c[b.length] = 0x80; return pad.ZeroPadding.pad(c); },
    unpad: function (b) { var u = pad.ZeroPadding.unpad(b); return u.subarray(0, u.length - 1); },
  };
  var mode = { CBC: { _n: 'CBC' }, ECB: { _n: 'ECB' }, CTR: { _n: 'CTR' }, CFB: { _n: 'CFB' }, OFB: { _n: 'OFB' } };

  function CipherParams(p) { for (var k in p) this[k] = p[k]; }
  CipherParams.prototype.toString = function (formatter) { return (formatter || this.formatter || OpenSSL).stringify(this); };
  var OpenSSL = {
    stringify: function (cp) {
      var ct = toBytesWA(cp.ciphertext);
      if (!cp.salt) return __b64Encode(ct);
      return __b64Encode(concatBytes([__latin1Encode('Salted__'), toBytesWA(cp.salt), ct]));
    },
    parse: function (s) {
      var b = __b64Decode(s);
      if (b.length >= 16 && __latin1Decode(b.subarray(0, 8)) === 'Salted__') {
        return new CipherParams({ ciphertext: fromBytes(b.subarray(16)), salt: fromBytes(b.subarray(8, 16)) });
      }
      return new CipherParams({ ciphertext: fromBytes(b) });
    },
  };
  var HexFormat = {
    stringify: function (cp) { return Hex.stringify(cp.ciphertext); },
    parse: function (s) { return new CipherParams({ ciphertext: Hex.parse(s) }); },
  };

  // OpenSSL's EVP_BytesToKey with MD5, as CryptoJS uses for passphrases.
  function evpKdf(passBytes, saltBytes, keyLen, ivLen) {
    var out = new Uint8Array(0), prev = new Uint8Array(0);
    while (out.length < keyLen + ivLen) {
      prev = __hexDecode(digestHex('MD5', concatBytes([prev, passBytes, saltBytes])));
      out = concatBytes([out, prev]);
    }
    return { key: out.subarray(0, keyLen), iv: out.subarray(keyLen, keyLen + ivLen) };
  }

  function aes(encrypt, keyBytes, ivBytes, cfg, data) {
    var m = (cfg.mode && cfg.mode._n) || 'CBC';
    var p = cfg.padding || pad.Pkcs7;
    if (encrypt) data = p.pad(data);
    var out = __hexDecode(__host_aes(encrypt, m, __hexEncode(keyBytes), ivBytes ? __hexEncode(ivBytes) : '', __hexEncode(data)));
    return encrypt ? out : p.unpad(out);
  }

  var AES = {
    encrypt: function (message, key, cfg) {
      cfg = cfg || {};
      var data = bytesOf(message);
      if (typeof key === 'string') {
        var salt = cfg.salt ? bytesOf(cfg.salt) : __hexDecode(__host_random(8));
        var d = evpKdf(__utf8Encode(key), salt, 32, 16);
        return new CipherParams({ ciphertext: fromBytes(aes(true, d.key, d.iv, cfg, data)), key: fromBytes(d.key), iv: fromBytes(d.iv), salt: fromBytes(salt), formatter: cfg.format || OpenSSL });
      }
      var iv = cfg.iv ? bytesOf(cfg.iv) : null;
      return new CipherParams({ ciphertext: fromBytes(aes(true, bytesOf(key), iv, cfg, data)), key: asWA(key), iv: cfg.iv, formatter: cfg.format || OpenSSL });
    },
    decrypt: function (ciphertext, key, cfg) {
      cfg = cfg || {};
      var cp = typeof ciphertext === 'string' ? (cfg.format || OpenSSL).parse(ciphertext) : ciphertext;
      var data = toBytesWA(asWA(cp.ciphertext));
      if (typeof key === 'string') {
        var d = evpKdf(__utf8Encode(key), cp.salt ? toBytesWA(asWA(cp.salt)) : new Uint8Array(0), 32, 16);
        return fromBytes(aes(false, d.key, d.iv, cfg, data));
      }
      return fromBytes(aes(false, bytesOf(key), cfg.iv ? bytesOf(cfg.iv) : null, cfg, data));
    },
  };

  return {
    lib: { WordArray: { create: function (v, n) { if (v == null) return new WordArray([], 0); if (Array.isArray(v)) return new WordArray(v, n); return fromBytes(__toBytes(v)); }, random: function (n) { return fromBytes(__hexDecode(__host_random(n))); } }, CipherParams: { create: function (p) { return new CipherParams(p); } } },
    enc: { Hex: Hex, Utf8: Utf8, Latin1: Latin1, Base64: Base64, Base64url: Base64url, Utf16: Utf16, Utf16BE: Utf16 },
    format: { OpenSSL: OpenSSL, Hex: HexFormat },
    algo: { MD5: MD5, SHA1: SHA1, SHA224: SHA224, SHA256: SHA256, SHA384: SHA384, SHA512: SHA512 },
    mode: mode, pad: pad,
    MD5: MD5, SHA1: SHA1, SHA224: SHA224, SHA256: SHA256, SHA384: SHA384, SHA512: SHA512,
    HmacMD5: hmac('MD5'), HmacSHA1: hmac('SHA-1'), HmacSHA224: hmac('SHA-224'), HmacSHA256: hmac('SHA-256'), HmacSHA384: hmac('SHA-384'), HmacSHA512: hmac('SHA-512'),
    PBKDF2: PBKDF2, AES: AES,
  };
})();
globalThis.CryptoJS = CryptoJS;

// Web Crypto: random values, UUIDs and digests (no subtle encryption yet).
globalThis.crypto = {
  getRandomValues: function (arr) { var b = __hexDecode(__host_random(arr.byteLength)); new Uint8Array(arr.buffer, arr.byteOffset, arr.byteLength).set(b); return arr; },
  randomUUID: function () {
    var b = __hexDecode(__host_random(16)); b[6] = (b[6] & 15) | 64; b[8] = (b[8] & 63) | 128; var h = __hexEncode(b);
    return h.slice(0, 8) + '-' + h.slice(8, 12) + '-' + h.slice(12, 16) + '-' + h.slice(16, 20) + '-' + h.slice(20);
  },
  subtle: {
    digest: function (alg, data) {
      var name = String(alg && alg.name ? alg.name : alg).toUpperCase();
      var b = __hexDecode(__host_digest(name, __hexEncode(__toBytes(data))));
      return Promise.resolve(b.buffer);
    },
  },
};

// ---- cheerio ---------------------------------------------------------------------------------
var cheerio = (function () {
  function el(id) {
    var node = { __nid: id, type: 'tag' };
    Object.defineProperty(node, 'name', { get: function () { return __host_dom_tag(id); } });
    Object.defineProperty(node, 'tagName', { get: function () { return __host_dom_tag(id); } });
    Object.defineProperty(node, 'attribs', { get: function () { return JSON.parse(__host_dom_attrs(id)); } });
    return node;
  }
  function Selection(ids, $) {
    this._ids = ids; this._$ = $; this.length = ids.length;
    for (var i = 0; i < ids.length; i++) this[i] = el(ids[i]);
  }
  function idsOf(x) {
    if (x == null) return [];
    if (x instanceof Selection) return x._ids;
    if (typeof x.__nid === 'number') return [x.__nid];
    if (Array.isArray(x)) { var out = []; x.forEach(function (y) { out = out.concat(idsOf(y)); }); return out; }
    return [];
  }
  function rel(sel, kind, selector) { return new Selection(JSON.parse(__host_dom_rel(JSON.stringify(sel._ids), kind, selector == null ? '' : String(selector))), sel._$); }
  Selection.prototype = {
    find: function (s) { if (typeof s !== 'string') return new Selection(idsOf(s), this._$); return new Selection(JSON.parse(__host_dom_find(JSON.stringify(this._ids), s)), this._$); },
    each: function (fn) { for (var i = 0; i < this._ids.length; i++) if (fn.call(this[i], i, this[i]) === false) break; return this; },
    map: function (fn) {
      var out = [];
      for (var i = 0; i < this._ids.length; i++) {
        var v = fn.call(this[i], i, this[i]);
        if (v == null) continue;
        if (Array.isArray(v)) out = out.concat(v); else out.push(v);
      }
      var res = out.slice();
      res.get = function (i) { return i === undefined ? out.slice() : out[i < 0 ? out.length + i : i]; };
      res.toArray = function () { return out.slice(); };
      return res;
    },
    filter: function (s) {
      var keep = [];
      for (var i = 0; i < this._ids.length; i++) {
        var ok = typeof s === 'function' ? s.call(this[i], i, this[i]) : __host_dom_is(this._ids[i], String(s));
        if (ok) keep.push(this._ids[i]);
      }
      return new Selection(keep, this._$);
    },
    not: function (s) { var drop = this.filter(s)._ids; return new Selection(this._ids.filter(function (id) { return drop.indexOf(id) < 0; }), this._$); },
    is: function (s) { return this.filter(s).length > 0; },
    has: function (s) { var self = this; return new Selection(this._ids.filter(function (id) { return JSON.parse(__host_dom_find(JSON.stringify([id]), s)).length > 0; }), this._$); },
    first: function () { return new Selection(this._ids.slice(0, 1), this._$); },
    last: function () { return new Selection(this._ids.slice(-1), this._$); },
    eq: function (i) { i = i < 0 ? this._ids.length + i : i; return new Selection(this._ids.slice(i, i + 1), this._$); },
    slice: function (a, b) { return new Selection(this._ids.slice(a, b), this._$); },
    get: function (i) { if (i === undefined) return this.toArray(); return this[i < 0 ? this.length + i : i]; },
    toArray: function () { var out = []; for (var i = 0; i < this.length; i++) out.push(this[i]); return out; },
    index: function () { return this._ids.length ? Number(__host_dom_index(this._ids[0])) : -1; },
    text: function () { return __host_dom_text(JSON.stringify(this._ids)); },
    html: function () { return this._ids.length ? __host_dom_html(this._ids[0], false) : null; },
    attr: function (name) {
      if (!this._ids.length) return undefined;
      if (name === undefined) return JSON.parse(__host_dom_attrs(this._ids[0]));
      var v = __host_dom_attr(this._ids[0], String(name));
      return v === null ? undefined : v;
    },
    prop: function (name) {
      if (name === 'outerHTML') return this._ids.length ? __host_dom_html(this._ids[0], true) : undefined;
      if (name === 'innerHTML') return this.html();
      if (name === 'textContent' || name === 'innerText') return this.text();
      if (name === 'tagName' || name === 'nodeName') return this._ids.length ? __host_dom_tag(this._ids[0]).toUpperCase() : undefined;
      return this.attr(name);
    },
    data: function (name) {
      if (name === undefined) {
        var all = this.attr() || {}, out = {};
        for (var k in all) if (k.indexOf('data-') === 0) out[k.slice(5).replace(/-([a-z])/g, function (m, c) { return c.toUpperCase(); })] = all[k];
        return out;
      }
      var v = this.attr('data-' + String(name).replace(/[A-Z]/g, function (c) { return '-' + c.toLowerCase(); }));
      if (v === undefined) return undefined;
      try { return JSON.parse(v); } catch (e) { return v; }
    },
    val: function () { return this.attr('value'); },
    hasClass: function (c) { var v = this.attr('class'); return !!v && (' ' + v + ' ').indexOf(' ' + c + ' ') >= 0; },
    parent: function (s) { return rel(this, 'parent', s); },
    parents: function (s) { return rel(this, 'parents', s); },
    closest: function (s) { return rel(this, 'closest', s); },
    children: function (s) { return rel(this, 'children', s); },
    contents: function () { return rel(this, 'children', null); },
    next: function (s) { return rel(this, 'next', s); },
    prev: function (s) { return rel(this, 'prev', s); },
    nextAll: function (s) { return rel(this, 'nextAll', s); },
    prevAll: function (s) { return rel(this, 'prevAll', s); },
    siblings: function (s) { return rel(this, 'siblings', s); },
    add: function (other) { return new Selection(this._ids.concat(idsOf(other)), this._$); },
    end: function () { return this; },
    toString: function () { return this._ids.map(function (id) { return __host_dom_html(id, true); }).join(''); },
  };
  Selection.prototype[Symbol.iterator] = function () { return this.toArray()[Symbol.iterator](); };

  function load(html) {
    var root = __host_dom_load(String(html == null ? '' : html));
    var $ = function (selector, context) {
      if (selector == null || selector === '') return new Selection([], $);
      if (typeof selector === 'function') { selector(); return new Selection([], $); }
      if (typeof selector !== 'string') return new Selection(idsOf(selector), $);
      var trimmed = selector.trim();
      if (trimmed.charAt(0) === '<') return new Selection(JSON.parse(__host_dom_fragment(trimmed)), $);
      var ctx = context == null ? [root] : typeof context === 'string' ? JSON.parse(__host_dom_find(JSON.stringify([root]), context)) : idsOf(context);
      return new Selection(JSON.parse(__host_dom_find(JSON.stringify(ctx), selector)), $);
    };
    $.html = function (x) { return x === undefined ? __host_dom_html(root, true) : idsOf(x).map(function (id) { return __host_dom_html(id, true); }).join(''); };
    $.text = function (x) { return __host_dom_text(JSON.stringify(x === undefined ? [root] : idsOf(x))); };
    $.root = function () { return new Selection([root], $); };
    $.load = load;
    return $;
  }
  return { load: load, default: { load: load } };
})();
globalThis.cheerio = cheerio;

// ---- require and CommonJS --------------------------------------------------------------------
globalThis.require = function (name) {
  switch (name) {
    case 'cheerio': case 'cheerio-without-node-native': case 'react-native-cheerio': return cheerio;
    case 'crypto-js': return CryptoJS;
    case 'buffer': return { Buffer: Buffer };
    case 'url': return { URL: URL, URLSearchParams: URLSearchParams };
    default: throw new Error("Module '" + name + "' isn't available to plugins");
  }
};
"""
}
