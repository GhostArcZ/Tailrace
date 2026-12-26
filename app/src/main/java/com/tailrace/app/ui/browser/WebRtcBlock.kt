package com.tailrace.app.ui.browser

/**
 * WebRTC (calls and peer connections in a page) sends over UDP, which the WebView's proxy doesn't
 * carry: a page can ask a public server for the phone's own address that way. While the Browser uses
 * a proxy, pages are given no `RTCPeerConnection` or related WebRTC constructors (see
 * [PageWebView.blockWebRtc]), so to them this is a browser without WebRTC. There is no WebView
 * setting for it; it is a script run before a page's own.
 */
internal object WebRtcBlock {
    const val SCRIPT = """(function(){var names=['RTCPeerConnection','webkitRTCPeerConnection','mozRTCPeerConnection','RTCDataChannel','RTCSessionDescription','RTCIceCandidate'];for(var i=0;i<names.length;i++){var n=names[i];try{delete window[n];}catch(e){}try{Object.defineProperty(window,n,{value:undefined,writable:false,configurable:false});}catch(e){}}})();"""
}
