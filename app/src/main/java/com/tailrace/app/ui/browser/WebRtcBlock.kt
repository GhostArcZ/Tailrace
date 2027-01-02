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
 * own HTML, before the script after them runs. An empty frame has loaded while it is still being added,
 * and the page can be told then: the script hears of every load first. A page can still put its own
 * function in place of these, as many do (`window.open`): the browser's own is never within its reach.
 *
 * A page can change what the language itself gives (`Array.prototype.forEach`, what every object
 * inherits, `window.length`), so the script uses nothing of it but what it took before the page ran.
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
      try { define(w, names[i], { __proto__: null, value: undefined, writable: false, configurable: false }); } catch (e) {}
    }
  }
  // False for another site's window, which throws at the first look into it: it has run the script itself.
  function protect(w) {
    try {
      if (!w) return false;
      var done = describe(w, names[0]);
      if (done && !done.configurable) return true;
      clean(w);
      hook(w);
      return true;
    } catch (e) { return false; }
  }
  // The frames in [w], and those in them.
  function frames(w) {
    try {
      for (var i = 0, frame; (frame = w[i]); i++) if (protect(frame)) frames(frame);
    } catch (e) {}
  }
  // Its own, and all of the page's: a function of one frame can be used on what is in another.
  // Its own as well, as it can be inside another site's frame, which can't be looked into from the top.
  function everywhere(w) {
    frames(w);
    try { if (w.top !== w) frames(w.top); } catch (e) {}
  }
  // [own] is the browser's own way from an element to its window.
  function getter(w, type, name, own) {
    var proto = w[type] && w[type].prototype, d = proto && describe(proto, name);
    if (!d || !d.get) return;
    define(proto, name, {
      __proto__: null,
      get: function () {
        var value = apply(d.get, this, []);
        try { protect(apply(own, this, [])); } catch (e) {}
        everywhere(w);
        return value;
      },
      enumerable: d.enumerable, configurable: d.configurable
    });
  }
  function setter(w, type, name) {
    var proto = w[type] && w[type].prototype, d = proto && describe(proto, name);
    if (!d || !d.set) return;
    define(proto, name, {
      __proto__: null,
      get: d.get,
      set: function (value) { apply(d.set, this, [value]); everywhere(w); },
      enumerable: d.enumerable, configurable: d.configurable
    });
  }
  // [then] gets what it was used on, and its result; [before] what it is used on, and the browser's own.
  function method(w, type, name, then, before) {
    var proto = w[type] && w[type].prototype, d = proto && describe(proto, name);
    if (!d || typeof d.value !== 'function') return;
    define(proto, name, {
      __proto__: null,
      value: function () {
        if (before) try { before(this, d.value); } catch (e) {}
        var result = apply(d.value, this, arguments);
        if (then) try { then(this, result); } catch (e) {}
        everywhere(w);
        return result;
      },
      enumerable: d.enumerable, configurable: d.configurable, writable: d.writable
    });
  }
  function methods(w, type, list) {
    for (var i = 0; i < list.length; i++) method(w, type, list[i]);
  }
  function hook(w) {
    // Before any listener of the page's: this one is the document's first, and hears of a load on its way down.
    var listen = w.EventTarget.prototype.addEventListener, loaded = function () { everywhere(w); };
    function hear(doc) { apply(listen, doc, ['load', loaded, true]); }
    hear(w.document);
    var i, types = ['HTMLIFrameElement', 'HTMLFrameElement', 'HTMLObjectElement'];
    for (i = 0; i < types.length; i++) {
      var proto = w[types[i]] && w[types[i]].prototype, found = proto && describe(proto, 'contentWindow');
      if (!found || !found.get) continue;
      getter(w, types[i], 'contentWindow', found.get);
      getter(w, types[i], 'contentDocument', found.get);
    }
    var view = describe(w.Document.prototype, 'defaultView').get;
    types = ['HTMLIFrameElement', 'HTMLObjectElement', 'HTMLEmbedElement'];
    for (i = 0; i < types.length; i++) {
      method(w, types[i], 'getSVGDocument', function (frame, doc) { if (doc) protect(apply(view, doc, [])); });
    }
    methods(w, 'Node', ['appendChild', 'insertBefore', 'replaceChild']);
    types = ['Element', 'Document', 'DocumentFragment', 'CharacterData'];
    for (i = 0; i < types.length; i++) {
      methods(w, types[i], ['append', 'prepend', 'replaceChildren', 'before', 'after', 'replaceWith', 'moveBefore']);
    }
    methods(w, 'Element', ['insertAdjacentElement', 'insertAdjacentHTML', 'setHTMLUnsafe', 'setHTML']);
    methods(w, 'Document', ['execCommand']);
    // These can start the document anew, without its listeners: written to first with nothing, so that it
    // has them before what is written loads.
    method(w, 'Document', 'open', hear);
    types = ['write', 'writeln'];
    for (i = 0; i < types.length; i++) method(w, 'Document', types[i], null, function (doc, write) { apply(write, doc, ['']); hear(doc); });
    methods(w, 'Range', ['insertNode', 'surroundContents']);
    methods(w, 'ShadowRoot', ['setHTMLUnsafe', 'setHTML']);
    setter(w, 'Element', 'innerHTML');
    setter(w, 'Element', 'outerHTML');
    setter(w, 'ShadowRoot', 'innerHTML');
    var open = w.open;
    define(w, 'open', {
      __proto__: null,
      value: function () { var made = apply(open, this, arguments); protect(made); return made; },
      enumerable: true, configurable: true, writable: true
    });
    new w.MutationObserver(function () { frames(w); }).observe(w.document, { __proto__: null, childList: true, subtree: true });
    frames(w);
  }
  clean(window);
  try { hook(window); } catch (e) {}
})();
"""
}
