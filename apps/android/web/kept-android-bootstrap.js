/*
 * Kept Android – Bootstrap
 *
 * Läuft im <head> vor dem Angular-Bundle (eingebunden von scripts/prepare-web.mjs).
 * Aufgaben:
 *   1. window.KEPT_API_URL aus dem Cookie übernehmen, den die native Hülle setzt.
 *   2. Sprachwechsel des Frontends an die native Seite melden (Widgets, Benachrichtigungen).
 *   3. navigator.geolocation über das native Standort-Plugin bereitstellen.
 *   4. Die Notification-API nachbilden, die der Android-WebView fehlt.
 *   5. Nach dem Login einmal pro Sitzung nach der Benachrichtigungs-Berechtigung fragen.
 *   6. Smart Capture ausschalten (SOF-106). Der native Code bleibt in der App.
 */
(function () {
  'use strict';
  if (window.__keptAndroidBootstrap) return;
  window.__keptAndroidBootstrap = true;

  var LOG = '[kept-android]';

  // 6. Smart Capture ist wie in Google Keep nicht Teil der App (SOF-106). Das
  // Frontend blendet Knopf, Hinweise und Modell-Download aus, solange der
  // Schalter auf 'false' steht (src/app/utils/platform.ts). Der Code bleibt.
  try { localStorage.setItem('kept_android_smart_capture_enabled', 'false'); } catch (error) {}

  function plugin(name) {
    var plugins = window.Capacitor && window.Capacitor.Plugins;
    return plugins ? plugins[name] : undefined;
  }

  // Wartet, bis ein natives Plugin samt Methode verfügbar ist. Capacitor
  // registriert die Plugins erst kurz nach dem Start der Seite.
  function whenPlugin(name, method, attempts, interval) {
    attempts = attempts || 40;
    interval = interval || 250;
    return new Promise(function (resolve) {
      var tries = 0;
      (function check() {
        var candidate = plugin(name);
        if (candidate && typeof candidate[method] === 'function') return resolve(candidate);
        if (++tries >= attempts) return resolve(null);
        setTimeout(check, interval);
      })();
    });
  }

  // 1. Serveradresse ---------------------------------------------------------
  // Normalerweise setzt ein natives Document-Start-Skript KEPT_API_URL schon vor
  // dieser Datei (server/WebBootstrap.kt). Der Cookie deckt den ersten Seitenaufbau
  // und WebViews ohne Document-Start-Skripte ab.
  if (!window.KEPT_API_URL) {
    var apiCookie = document.cookie.match(/(?:^|;\s*)KEPT_API_URL=([^;]*)/);
    if (apiCookie && apiCookie[1]) window.KEPT_API_URL = decodeURIComponent(apiCookie[1]);
  }

  // 2. Sprache ---------------------------------------------------------------
  var languageQueue = null;
  var languageSending = false;
  function flushLanguage() {
    if (languageSending || !languageQueue) return;
    languageSending = true;
    whenPlugin('KeptLanguage', 'setLanguage').then(function (native) {
      var next = languageQueue;
      languageQueue = null;
      languageSending = false;
      if (!native || !next) return;
      native.setLanguage(next).catch(function (error) {
        console.warn(LOG, 'Sprache konnte nicht an Android übergeben werden', error);
      });
      if (languageQueue) flushLanguage();
    });
  }
  window.addEventListener('kept-language-changed', function (event) {
    var detail = event && event.detail;
    if (!detail || typeof detail.language !== 'string') return;
    languageQueue = {
      preference: typeof detail.preference === 'string' ? detail.preference : 'system',
      language: detail.language,
      direction: detail.direction === 'rtl' ? 'rtl' : 'ltr'
    };
    flushLanguage();
  });

  // 3. Standort --------------------------------------------------------------
  var webGeolocation = navigator.geolocation;

  function positionError(code, message) {
    return { code: code, message: message, PERMISSION_DENIED: 1, POSITION_UNAVAILABLE: 2, TIMEOUT: 3 };
  }

  function nativePosition(success, failure, options) {
    whenPlugin('KeptGeofence', 'getCurrentLocation', 8).then(function (geo) {
      if (!geo) {
        if (webGeolocation) return webGeolocation.getCurrentPosition(success, failure, options);
        if (failure) failure(positionError(2, 'Location is unavailable.'));
        return;
      }
      geo.getPermissionStatus()
        .then(function (status) {
          return status && status.foregroundGranted ? status : geo.requestForegroundLocationPermission();
        })
        .then(function (status) {
          if (!status || !status.foregroundGranted) {
            if (failure) failure(positionError(1, 'Location permission was denied.'));
            return;
          }
          return geo.getCurrentLocation().then(function (location) {
            if (!success) return;
            success({
              coords: {
                latitude: location.latitude,
                longitude: location.longitude,
                accuracy: location.accuracy || 0,
                altitude: null,
                altitudeAccuracy: null,
                heading: null,
                speed: null
              },
              timestamp: location.time || Date.now()
            });
          });
        })
        .catch(function (error) {
          console.warn(LOG, 'Nativer Standort fehlgeschlagen', error);
          if (failure) failure(positionError(2, 'Location is unavailable.'));
        });
    });
  }

  var watches = {};
  var nextWatchId = 1;
  try {
    Object.defineProperty(navigator, 'geolocation', {
      configurable: true,
      value: {
        getCurrentPosition: nativePosition,
        watchPosition: function (success, failure, options) {
          var id = nextWatchId++;
          var every = Math.max(1000, (options && options.maximumAge) || 10000);
          nativePosition(success, failure, options);
          watches[id] = setInterval(function () { nativePosition(success, failure, options); }, every);
          return id;
        },
        clearWatch: function (id) {
          clearInterval(watches[id]);
          delete watches[id];
        }
      }
    });
  } catch (error) {
    console.warn(LOG, 'Standort-Brücke konnte nicht installiert werden', error);
  }

  // 4. Benachrichtigungen ----------------------------------------------------
  // Die Android-WebView kennt window.Notification nicht. Kept nutzt die API für
  // Erinnerungen im Vordergrund; die native Seite zeigt sie stattdessen an.
  if (typeof window.Notification === 'undefined') {
    var permissionState = 'default';

    var syncPermission = function (status) {
      permissionState = status && status.granted === true ? 'granted' : 'default';
      return status;
    };

    var ensurePermission = function (native) {
      return native.getNotificationPermissionStatus()
        .then(syncPermission)
        .then(function (status) {
          if (status && status.granted === true) return status;
          return native.requestNotificationPermission().then(syncPermission);
        });
    };

    var AndroidNotification = function (title, options) {
      options = options || {};
      this.title = title || '';
      this.body = options.body || '';
      this.tag = options.tag || '';
      this.data = options.data;
      var payload = {
        title: this.title || 'Reminder',
        body: this.body,
        tag: this.tag,
        deepLink: options.deepLink || (options.data && options.data.deepLink) || ''
      };
      whenPlugin('KeptGeofence', 'postNotification', 8).then(function (native) {
        if (!native) return console.warn(LOG, 'Benachrichtigungs-Plugin nicht verfügbar');
        ensurePermission(native)
          .then(function (status) {
            if (!status || status.granted !== true) return;
            return native.postNotification(payload);
          })
          .catch(function (error) { console.warn(LOG, 'Benachrichtigung fehlgeschlagen', error); });
      });
    };
    AndroidNotification.prototype.close = function () {};
    AndroidNotification.prototype.addEventListener = function () {};
    AndroidNotification.prototype.removeEventListener = function () {};

    Object.defineProperty(AndroidNotification, 'permission', {
      get: function () { return permissionState; }
    });

    AndroidNotification.requestPermission = function (callback) {
      var native = plugin('KeptGeofence');
      var request = native && typeof native.requestNotificationPermission === 'function'
        ? native.requestNotificationPermission().then(function (status) {
            permissionState = status && status.granted === true ? 'granted' : 'denied';
            return permissionState;
          }).catch(function () { return 'denied'; })
        : Promise.resolve(permissionState);
      return request.then(function (result) {
        if (typeof callback === 'function') callback(result);
        return result;
      });
    };

    window.Notification = AndroidNotification;

    whenPlugin('KeptGeofence', 'getNotificationPermissionStatus').then(function (native) {
      if (native) native.getNotificationPermissionStatus().then(syncPermission).catch(function () {});
    });

    // 5. Einmal pro Sitzung nach dem Login um Erlaubnis bitten.
    var PROMPTED = 'kept_android_notification_prompted';
    var askAfterLogin = function () {
      if (sessionStorage.getItem(PROMPTED) === '1') return true;
      if (!localStorage.getItem('gk_session')) return false;
      var native = plugin('KeptGeofence');
      if (!native || typeof native.requestNotificationPermission !== 'function') return false;
      sessionStorage.setItem(PROMPTED, '1');
      ensurePermission(native).catch(function (error) {
        console.warn(LOG, 'Abfrage der Benachrichtigungs-Berechtigung fehlgeschlagen', error);
      });
      return true;
    };
    var loginTimer = setInterval(function () {
      if (askAfterLogin()) clearInterval(loginTimer);
    }, 1000);
    setTimeout(function () { clearInterval(loginTimer); }, 60000);
  }
})();
