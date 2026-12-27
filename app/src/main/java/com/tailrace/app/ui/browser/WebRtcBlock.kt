package com.tailrace.app.ui.browser

/**
 * WebRTC (calls and peer connections in a page) sends over UDP, which the WebView's proxy doesn't
 * carry: a page can ask a public server for the phone's own address that way. While the Browser uses
 * a proxy, pages are given no `RTCPeerConnection` or related WebRTC constructors (see
 * [PageWebView.blockWebRtc]), so to them this is a browser without WebRTC. There is no WebView
 * setting for it; it is a script run before a page's own.
 *
 * The WebView runs the script in the frames it loads, not in an empty one that a page has just made
 * and can use at once, with constructors of its own. So whatever gives a page such a frame (adding
 * it, asking for its window, a new window) cleans it first; the observer sees the ones in the page's
 * own HTML, before the script after them runs.
 */
internal object WebRtcBlock {
    val SCRIPT = """
(function () {
  'use strict';
  var names = ['RTCPeerConnection', 'webkitRTCPeerConnection', 'mozRTCPeerConnection', 'RTCDataChannel', 'RTCSessionDescription', 'RTCIceCandidate'];
  var describe = Object.getOwnPropertyDescriptor, define = Object.defineProperty, apply = Reflect.apply;
  function clean(w) {
    for (var i = 0; i < names.length; i++) {
      try { delete w[names[i]]; } catch (e) {}
      try { define(w, names[i], { value: undefined, writable: false, configurable: false }); } catch (e) {}
    }
  }
  // Another site's window throws at the first look into it: it has run the script itself.
  function protect(w) {
    try {
      if (!w) return;
      var done = describe(w, names[0]);
      if (done && !done.configurable) return;
      clean(w);
      hook(w);
    } catch (e) {}
  }
  function frames(w) {
    try { for (var i = 0; i < w.length; i++) protect(w[i]); } catch (e) {}
  }
  function windowOf(value) {
    try { return value && value.nodeType === 9 ? value.defaultView : value; } catch (e) { return null; }
  }
  function getter(w, type, name) {
    var proto = w[type] && w[type].prototype, d = proto && describe(proto, name);
    if (!d || !d.get) return;
    define(proto, name, {
      get: function () { var value = apply(d.get, this, []); protect(windowOf(value)); return value; },
      enumerable: d.enumerable, configurable: false
    });
  }
  function setter(w, type, name) {
    var proto = w[type] && w[type].prototype, d = proto && describe(proto, name);
    if (!d || !d.set) return;
    define(proto, name, {
      get: d.get,
      set: function (value) { apply(d.set, this, [value]); frames(w); },
      enumerable: d.enumerable, configurable: false
    });
  }
  function method(w, type, name) {
    var proto = w[type] && w[type].prototype, d = proto && describe(proto, name);
    if (!d || typeof d.value !== 'function') return;
    define(proto, name, {
      value: function () { var result = apply(d.value, this, arguments); frames(w); return result; },
      enumerable: d.enumerable, configurable: false, writable: false
    });
  }
  function hook(w) {
    ['HTMLIFrameElement', 'HTMLFrameElement', 'HTMLObjectElement'].forEach(function (type) {
      getter(w, type, 'contentWindow');
      getter(w, type, 'contentDocument');
    });
    ['appendChild', 'insertBefore', 'replaceChild'].forEach(function (name) { method(w, 'Node', name); });
    ['append', 'prepend', 'replaceChildren', 'before', 'after', 'replaceWith', 'moveBefore'].forEach(function (name) {
      ['Element', 'Document', 'DocumentFragment', 'CharacterData'].forEach(function (type) { method(w, type, name); });
    });
    ['insertAdjacentElement', 'insertAdjacentHTML', 'setHTMLUnsafe', 'setHTML'].forEach(function (name) { method(w, 'Element', name); });
    ['write', 'writeln', 'open', 'execCommand'].forEach(function (name) { method(w, 'Document', name); });
    ['insertNode', 'surroundContents'].forEach(function (name) { method(w, 'Range', name); });
    ['innerHTML', 'outerHTML'].forEach(function (name) { setter(w, 'Element', name); });
    ['innerHTML', 'setHTMLUnsafe', 'setHTML'].forEach(function (name) { setter(w, 'ShadowRoot', name); method(w, 'ShadowRoot', name); });
    var open = w.open;
    define(w, 'open', {
      value: function () { var made = apply(open, this, arguments); protect(made); return made; },
      enumerable: true, configurable: false, writable: false
    });
    new w.MutationObserver(function () { frames(w); }).observe(w.document, { childList: true, subtree: true });
    frames(w);
  }
  clean(window);
  try { hook(window); } catch (e) {}
})();
"""
}
