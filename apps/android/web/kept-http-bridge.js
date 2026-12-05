/*
 * Kept Android – HTTP-Bridge für Gateway-Header
 *
 * Steht vor dem Kept-Server ein Zugangs-Gateway (z. B. Cloudflare Access), das
 * eigene Header verlangt, scheitern Browser-Anfragen schon an der CORS-Vorabprüfung.
 * Sind in der App solche Header eingerichtet, laufen alle Anfragen an
 * <Server>/api deshalb nativ über KeptConnectionHeaders.performRequest.
 * Ohne eingerichtete Header bleibt alles beim normalen fetch/XMLHttpRequest.
 */
(function () {
  'use strict';
  if (window.__keptHttpBridge) return;
  window.__keptHttpBridge = true;

  var RealXHR = window.XMLHttpRequest;
  var realFetch = window.fetch ? window.fetch.bind(window) : null;
  var CHUNK = 0x8000;

  function plugin() {
    var plugins = window.Capacitor && window.Capacitor.Plugins;
    return plugins && plugins.KeptConnectionHeaders;
  }

  function toBase64(bytes) {
    var binary = '';
    for (var i = 0; i < bytes.length; i += CHUNK) {
      binary += String.fromCharCode.apply(null, bytes.subarray(i, i + CHUNK));
    }
    return btoa(binary);
  }

  function fromBase64(text) {
    var binary = atob(text || '');
    var bytes = new Uint8Array(binary.length);
    for (var i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    return bytes;
  }

  // Nur API-Anfragen an den eingerichteten Server.
  function isApiUrl(url) {
    try {
      if (!window.KEPT_API_URL) return false;
      var target = new URL(url, document.baseURI);
      var base = new URL(window.KEPT_API_URL, document.baseURI);
      return target.origin === base.origin && target.pathname.indexOf('/api') === 0;
    } catch (e) {
      return false;
    }
  }

  var bridgeEnabled = null;
  function headersConfigured() {
    if (!bridgeEnabled) {
      var native = plugin();
      bridgeEnabled = native && typeof native.getEnabledHeaders === 'function'
        ? native.getEnabledHeaders()
            .then(function (result) { return !!(result && result.headers && result.headers.length); })
            .catch(function () { return false; })
        : Promise.resolve(false);
    }
    return bridgeEnabled;
  }

  function shouldBridge(url) {
    if (!isApiUrl(url)) return Promise.resolve(false);
    return headersConfigured();
  }

  // Wandelt einen beliebigen Request-Body in Bytes um; FormData bekommt seinen multipart-Typ.
  function encodeBody(body) {
    if (body === undefined || body === null) return Promise.resolve({ bytes: null, type: null });
    if (typeof body === 'string') return Promise.resolve({ bytes: new TextEncoder().encode(body), type: null });
    if (body instanceof ArrayBuffer) return Promise.resolve({ bytes: new Uint8Array(body), type: null });
    if (ArrayBuffer.isView(body)) {
      return Promise.resolve({ bytes: new Uint8Array(body.buffer, body.byteOffset, body.byteLength), type: null });
    }
    var wrapped = new Response(body);
    return wrapped.arrayBuffer().then(function (buffer) {
      return { bytes: new Uint8Array(buffer), type: wrapped.headers.get('content-type') };
    });
  }

  function send(request) {
    var native = plugin();
    if (!native || typeof native.performRequest !== 'function') {
      return Promise.reject(new Error('Kept connection bridge is unavailable.'));
    }
    return native.performRequest(request);
  }

  // -------------------------------------------------------------------------
  // fetch
  // -------------------------------------------------------------------------

  if (realFetch) {
    window.fetch = function (input, init) {
      var request;
      try {
        request = new Request(input, init);
      } catch (error) {
        return realFetch(input, init);
      }
      return shouldBridge(request.url).then(function (bridge) {
        if (!bridge) return realFetch(input, init);
        var headers = {};
        request.headers.forEach(function (value, name) { headers[name] = value; });
        var bodyPromise = request.method === 'GET' || request.method === 'HEAD'
          ? Promise.resolve(null)
          : request.arrayBuffer().then(function (buffer) { return buffer.byteLength ? new Uint8Array(buffer) : null; });
        return bodyPromise.then(function (bytes) {
          return send({ url: request.url, method: request.method, headers: headers, bodyBase64: bytes ? toBase64(bytes) : '' });
        }).then(function (result) {
          var noBody = result.status === 204 || result.status === 205 || result.status === 304 || request.method === 'HEAD';
          return new Response(noBody ? null : fromBase64(result.bodyBase64), {
            status: result.status,
            statusText: result.statusText || '',
            headers: result.headers || {}
          });
        }).catch(function (error) {
          throw new TypeError('Failed to fetch: ' + (error && error.message ? error.message : error));
        });
      });
    };
  }

  // -------------------------------------------------------------------------
  // XMLHttpRequest
  // -------------------------------------------------------------------------

  var UNSENT = 0, OPENED = 1, HEADERS_RECEIVED = 2, LOADING = 3, DONE = 4;

  function BridgedXHR() {
    var target = new EventTarget();
    this._target = target;
    this.upload = new EventTarget();
    this.readyState = UNSENT;
    this.status = 0;
    this.statusText = '';
    this.response = null;
    this.responseText = '';
    this.responseURL = '';
    this.responseType = '';
    this.timeout = 0;
    this.withCredentials = false;
    this._headers = {};
    this._responseHeaders = {};
    this._real = null;
    this._aborted = false;
  }

  BridgedXHR.prototype = {
    UNSENT: UNSENT, OPENED: OPENED, HEADERS_RECEIVED: HEADERS_RECEIVED, LOADING: LOADING, DONE: DONE,

    addEventListener: function (type, listener, options) { this._target.addEventListener(type, listener, options); },
    removeEventListener: function (type, listener, options) { this._target.removeEventListener(type, listener, options); },
    dispatchEvent: function (event) {
      var handler = this['on' + event.type];
      if (typeof handler === 'function') handler.call(this, event);
      return this._target.dispatchEvent(event);
    },

    _emit: function (type, loaded, total) {
      var event = typeof ProgressEvent === 'function'
        ? new ProgressEvent(type, { lengthComputable: total > 0, loaded: loaded || 0, total: total || 0 })
        : new Event(type);
      this.dispatchEvent(event);
    },

    _setState: function (state) {
      this.readyState = state;
      this._emit('readystatechange');
    },

    open: function (method, url, async, user, password) {
      this._method = String(method || 'GET').toUpperCase();
      this._url = new URL(url, document.baseURI).href;
      this._async = async !== false;
      this._user = user;
      this._password = password;
      this._headers = {};
      this._aborted = false;
      this._setState(OPENED);
    },

    setRequestHeader: function (name, value) {
      var key = String(name);
      this._headers[key] = this._headers[key] ? this._headers[key] + ', ' + value : String(value);
    },

    overrideMimeType: function (mime) { this._mime = mime; },

    getResponseHeader: function (name) {
      if (this._real) return this._real.getResponseHeader(name);
      var value = this._responseHeaders[String(name).toLowerCase()];
      return value === undefined ? null : value;
    },

    getAllResponseHeaders: function () {
      if (this._real) return this._real.getAllResponseHeaders();
      var headers = this._responseHeaders;
      return Object.keys(headers).map(function (name) { return name + ': ' + headers[name]; }).join('\r\n');
    },

    abort: function () {
      this._aborted = true;
      if (this._timer) clearTimeout(this._timer);
      if (this._real) return this._real.abort();
      if (this.readyState !== UNSENT && this.readyState !== DONE) {
        this._setState(DONE);
        this._emit('abort');
        this._emit('loadend');
      }
      this.readyState = UNSENT;
    },

    send: function (body) {
      var self = this;
      shouldBridge(this._url).then(function (bridge) {
        if (self._aborted) return;
        if (bridge) self._sendBridged(body);
        else self._sendReal(body);
      });
    },

    // Normales XHR, Zustände und Ereignisse werden durchgereicht.
    _sendReal: function (body) {
      var self = this;
      var real = new RealXHR();
      this._real = real;
      real.open(this._method, this._url, this._async, this._user, this._password);
      Object.keys(this._headers).forEach(function (name) { real.setRequestHeader(name, self._headers[name]); });
      real.responseType = this.responseType;
      real.timeout = this.timeout;
      real.withCredentials = this.withCredentials;
      if (this._mime) real.overrideMimeType(this._mime);
      var sync = function () {
        self.readyState = real.readyState;
        self.status = real.status;
        self.statusText = real.statusText;
        self.responseURL = real.responseURL;
        if (real.readyState === DONE || real.readyState === LOADING) {
          try { self.response = real.response; } catch (e) {}
          if (real.responseType === '' || real.responseType === 'text') {
            try { self.responseText = real.responseText; } catch (e) {}
          }
        }
      };
      ['readystatechange', 'loadstart', 'progress', 'load', 'error', 'abort', 'timeout', 'loadend'].forEach(function (type) {
        real.addEventListener(type, function (event) {
          sync();
          self._emit(type, event.loaded, event.total);
        });
      });
      ['loadstart', 'progress', 'load', 'error', 'abort', 'timeout', 'loadend'].forEach(function (type) {
        real.upload.addEventListener(type, function (event) {
          self.upload.dispatchEvent(new ProgressEvent(type, { lengthComputable: event.lengthComputable, loaded: event.loaded, total: event.total }));
        });
      });
      real.send(body);
    },

    _sendBridged: function (body) {
      var self = this;
      this._emit('loadstart');
      encodeBody(body).then(function (encoded) {
        if (self._aborted) return null;
        var headers = Object.assign({}, self._headers);
        var hasType = Object.keys(headers).some(function (name) { return name.toLowerCase() === 'content-type'; });
        if (encoded.type && !hasType) headers['Content-Type'] = encoded.type;
        var size = encoded.bytes ? encoded.bytes.length : 0;
        self.upload.dispatchEvent(new ProgressEvent('loadstart', { lengthComputable: true, loaded: 0, total: size }));
        if (self.timeout > 0) {
          self._timer = setTimeout(function () {
            if (self.readyState === DONE) return;
            self._aborted = true;
            self._setState(DONE);
            self._emit('timeout');
            self._emit('loadend');
          }, self.timeout);
        }
        return send({
          url: self._url,
          method: self._method,
          headers: headers,
          bodyBase64: encoded.bytes ? toBase64(encoded.bytes) : '',
          timeoutMs: self.timeout > 0 ? self.timeout : undefined
        }).then(function (result) {
          self.upload.dispatchEvent(new ProgressEvent('progress', { lengthComputable: true, loaded: size, total: size }));
          self.upload.dispatchEvent(new ProgressEvent('load', { lengthComputable: true, loaded: size, total: size }));
          return result;
        });
      }).then(function (result) {
        if (!result || self._aborted) return;
        if (self._timer) clearTimeout(self._timer);
        self._deliver(result);
      }).catch(function () {
        if (self._aborted) return;
        if (self._timer) clearTimeout(self._timer);
        self.status = 0;
        self._setState(DONE);
        self._emit('error');
        self._emit('loadend');
      });
    },

    _deliver: function (result) {
      var bytes = fromBase64(result.bodyBase64);
      this.status = result.status;
      this.statusText = result.statusText || '';
      this.responseURL = result.url || this._url;
      var headers = {};
      Object.keys(result.headers || {}).forEach(function (name) { headers[name.toLowerCase()] = result.headers[name]; });
      this._responseHeaders = headers;
      this._setState(HEADERS_RECEIVED);
      this._setState(LOADING);
      var type = this._mime || headers['content-type'] || '';
      var text = function () { return new TextDecoder().decode(bytes); };
      switch (this.responseType) {
        case 'arraybuffer':
          this.response = bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength);
          break;
        case 'blob':
          this.response = new Blob([bytes], { type: type });
          break;
        case 'json':
          try { this.response = bytes.length ? JSON.parse(text()) : null; } catch (e) { this.response = null; }
          break;
        default:
          this.responseText = text();
          this.response = this.responseText;
      }
      this._emit('progress', bytes.length, bytes.length);
      this._setState(DONE);
      this._emit('load', bytes.length, bytes.length);
      this._emit('loadend', bytes.length, bytes.length);
    }
  };

  BridgedXHR.UNSENT = UNSENT;
  BridgedXHR.OPENED = OPENED;
  BridgedXHR.HEADERS_RECEIVED = HEADERS_RECEIVED;
  BridgedXHR.LOADING = LOADING;
  BridgedXHR.DONE = DONE;

  window.XMLHttpRequest = BridgedXHR;
})();
