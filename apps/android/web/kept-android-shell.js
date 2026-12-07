/*
 * Kept Android – Shell-Anpassungen im laufenden Frontend
 *
 * Ergänzt kept-android.css um Zustände, die sich nur zur Laufzeit erkennen lassen:
 *   - kept-android-keyboard-open:  die Bildschirmtastatur ist offen
 *   - kept-android-compose-active: der Vollbild-Editor (mobile-compose-mode) ist offen
 *   - kept-android-scrolled:       die Notizen sind unter die Suchleiste gescrollt (SOF-106)
 * Im Editor übernimmt die Navigationsleiste die Notizfarbe (Plugin KeptSystemUi),
 * die Statussymbole folgen dem Kept-Theme (Plugin SystemBars).
 */
(function () {
  'use strict';
  if (window.__keptAndroidShell) return;
  window.__keptAndroidShell = true;

  var COMPOSE_SELECTOR = 'app-input .mobile-compose-mode';
  var KEYBOARD_CLASS = 'kept-android-keyboard-open';
  var COMPOSE_CLASS = 'kept-android-compose-active';
  // Ab dieser Höhe (CSS-Pixel) gilt eine Verkleinerung des Viewports als Tastatur.
  var KEYBOARD_MIN_HEIGHT = 80;

  var root = document.documentElement;
  var keyboardFromNative = null; // null = noch kein natives Ereignis, Viewport auswerten
  var composeWasOpen = false;
  var navigationColor = null;
  var barTheme = null;
  var frame = 0;

  function plugin(name) {
    var plugins = window.Capacitor && window.Capacitor.Plugins;
    return plugins ? plugins[name] : undefined;
  }

  function toggleOnRoots(name, on) {
    root.classList.toggle(name, on);
    if (document.body) document.body.classList.toggle(name, on);
  }

  function hideKeyboard() {
    var active = document.activeElement;
    if (active instanceof HTMLElement && active.closest(COMPOSE_SELECTOR)) active.blur();
    var keyboard = plugin('Keyboard');
    if (keyboard && typeof keyboard.hide === 'function') keyboard.hide().catch(function () {});
    keyboardFromNative = false;
    toggleOnRoots(KEYBOARD_CLASS, false);
  }

  // Neue Notiz (SOF-106): wie in Google Keep gleich mit Cursor im Text und offener Tastatur.
  function focusNewNote(editor) {
    var focus = function () {
      var body = editor.querySelector('.note-body:not(.ph)[contenteditable="true"]');
      if (!(body instanceof HTMLElement) || !document.contains(body)) return;
      if (document.activeElement !== body) body.focus({ preventScroll: true });
      var keyboard = plugin('Keyboard');
      if (keyboard && typeof keyboard.show === 'function') keyboard.show().catch(function () {});
    };
    setTimeout(focus, 150);
    setTimeout(focus, 450);
  }

  function isNewNote(editor) {
    return !!editor.querySelector('.note-container.mobile-new-note-empty');
  }

  // Liegen Notizen unter der Suchleiste, bekommt sie wie in Keep einen Hintergrund (SOF-106).
  var SCROLLED_CLASS = 'kept-android-scrolled';
  function updateScrolled(event) {
    var target = event && event.target;
    var element = !target || target === document ? document.scrollingElement : target;
    if (!(element instanceof Element) || (element !== document.scrollingElement && !element.querySelector('app-notes'))) return;
    root.classList.toggle(SCROLLED_CLASS, element.scrollTop > 4);
  }

  // Beim Öffnen des Editors setzt Angular den Fokus ins Textfeld. Auf dem Telefon
  // soll die Tastatur bei vorhandenen Notizen aber erst nach einem Tipp erscheinen.
  function suppressAutofocus() {
    hideKeyboard();
    requestAnimationFrame(hideKeyboard);
    setTimeout(hideKeyboard, 100);
  }

  function hexFromCss(color) {
    var parts = color && color.match(/\d+(\.\d+)?/g);
    if (!parts || parts.length < 3) return null;
    return '#' + parts.slice(0, 3).map(function (value) {
      return Math.round(Number(value)).toString(16).padStart(2, '0');
    }).join('');
  }

  function isLight(hex) {
    var r = parseInt(hex.slice(1, 3), 16);
    var g = parseInt(hex.slice(3, 5), 16);
    var b = parseInt(hex.slice(5, 7), 16);
    return (0.299 * r + 0.587 * g + 0.114 * b) / 255 > 0.5;
  }

  function updateNavigationBar(editor, force) {
    var systemUi = plugin('KeptSystemUi');
    if (!systemUi) return;
    if (editor) {
      var light = document.body && document.body.classList.contains('light-theme');
      var noteMain = editor.querySelector('.note-main');
      var color = (noteMain && hexFromCss(getComputedStyle(noteMain).backgroundColor)) || (light ? '#ffffff' : '#202124');
      if (color === navigationColor && !force) return;
      navigationColor = color;
      systemUi.setNavigationBar({ color: color, darkIcons: isLight(color) }).catch(function () {});
    } else if (navigationColor !== null || force) {
      navigationColor = null;
      systemUi.resetNavigationBar().catch(function () {});
    }
  }

  // Statussymbole passend zum Kept-Theme (hell/dunkel), unabhängig vom System-Theme.
  // Im Editor färbt KeptSystemUi die Navigationsleiste, dann nur die Statusleiste setzen.
  function updateBarStyle(composeOpen) {
    var systemBars = plugin('SystemBars');
    if (!systemBars || typeof systemBars.setStyle !== 'function' || !document.body) return;
    var light = document.body.classList.contains('light-theme');
    var key = (light ? 'light' : 'dark') + (composeOpen ? ':compose' : '');
    if (key === barTheme) return;
    barTheme = key;
    systemBars.setStyle({ style: light ? 'LIGHT' : 'DARK', bar: composeOpen ? 'StatusBar' : '' }).catch(function () {});
  }

  function keyboardFromViewport() {
    var viewport = window.visualViewport;
    if (!viewport) return false;
    return window.innerHeight - viewport.height - viewport.offsetTop > KEYBOARD_MIN_HEIGHT;
  }

  function update() {
    frame = 0;
    if (!document.body) return;
    var editor = document.querySelector(COMPOSE_SELECTOR);
    var composeOpen = !!editor;
    if (composeOpen && !composeWasOpen) {
      if (isNewNote(editor)) focusNewNote(editor);
      else suppressAutofocus();
    }
    updateNavigationBar(editor, composeOpen !== composeWasOpen);
    updateBarStyle(composeOpen);
    composeWasOpen = composeOpen;
    toggleOnRoots(COMPOSE_CLASS, composeOpen);
    toggleOnRoots(KEYBOARD_CLASS, keyboardFromNative === null ? keyboardFromViewport() : keyboardFromNative);
  }

  function schedule() {
    if (!frame) frame = requestAnimationFrame(update);
  }

  function listenToKeyboard(attempt) {
    var keyboard = plugin('Keyboard');
    if (!keyboard || typeof keyboard.addListener !== 'function') {
      if (attempt < 40) setTimeout(function () { listenToKeyboard(attempt + 1); }, 250);
      return;
    }
    var shown = function () { keyboardFromNative = true; schedule(); };
    var hidden = function () { keyboardFromNative = false; schedule(); };
    keyboard.addListener('keyboardWillShow', shown);
    keyboard.addListener('keyboardDidShow', shown);
    keyboard.addListener('keyboardWillHide', hidden);
    keyboard.addListener('keyboardDidHide', hidden);
  }

  function start() {
    schedule();
    listenToKeyboard(0);
    new MutationObserver(schedule).observe(root, {
      attributes: true,
      attributeFilter: ['class', 'style', 'hidden'],
      childList: true,
      subtree: true
    });
    window.addEventListener('resize', schedule, { passive: true });
    document.addEventListener('scroll', updateScrolled, { passive: true, capture: true });
    if (window.visualViewport) {
      window.visualViewport.addEventListener('resize', schedule, { passive: true });
      window.visualViewport.addEventListener('scroll', schedule, { passive: true });
    }
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start, { once: true });
  else start();
})();
