package com.tailrace.app.ui.browser

import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * What the page's own script hook saw: an answer the page got from fetch or XHR, or an address
 * inside one. [page]: the frame that asked (the referrer its requests carry).
 */
data class PageReport(
    val kind: Kind,
    val url: String,
    val page: String?,
    /** For [Kind.MEDIA]: the answer's type, length, status, and whether a byte range was asked for. */
    val type: String? = null,
    val length: Long? = null,
    val status: Int = 0,
    val ranged: Boolean = false,
    /** For [Kind.TEXT] the playlist; for [Kind.FORM] what the form sends, URL-encoded. */
    val text: String? = null,
) {
    enum class Kind {
        /** A stream's playlist, by its type or its first bytes, whatever its address. */
        MANIFEST,

        /** A video or audio answer (a file, or a piece of one). */
        MEDIA,

        /** A media address inside a JSON or text answer (a player's settings, an API's answer). */
        LINK,

        /** A video of the page, or of a frame in it, began to play: its address, or its frame's when a script feeds it. */
        PLAYING,

        /** A playlist's own text, for one with no address to read it from; [url]: its `blob:` address, where it came from, or empty. */
        TEXT,

        /** A form is being sent (POST) to [url]: what it answers can be a file. */
        FORM,

        /** The page opens a window for [url]. */
        WINDOW,

        /** An advert's own video: an ad server's answer (VAST) names it. */
        ADVERT,
    }

    companion object {
        private const val MAX_MESSAGE = 8192

        /** ...and one that carries a text: a whole playlist, escaped. */
        private const val MAX_TEXT_MESSAGE = 4_000_000

        /** ...or a form: at most 64 KB of it, with its address and its page's. */
        private const val MAX_FORM_MESSAGE = 80 * 1024

        /**
         * What a message of the hook may say, by who sent it: any frame can send one, also an advert's, and
         * say what it likes. [origin]: the frame it came from (`https://site.example`, or "null" for a
         * sandboxed one), as the WebView knows it. A form is sent as the user, so a frame other than the
         * page itself may only tell of one that goes to its own site; and only the page's own site
         * says which window was asked for, as that is opened as the page's wish.
         */
        fun heard(message: String?, origin: String?, isMainFrame: Boolean, top: String?): PageReport? {
            val report = parse(message) ?: return null
            val own = when (report.kind) {
                Kind.FORM -> isMainFrame || sameOrigin(origin, report.url)
                Kind.WINDOW -> isMainFrame || sameOrigin(origin, top)
                else -> true
            }
            if (!own) return null
            return when {
                sameOrigin(origin, report.page) -> report
                // One without an address of its own (a frame the page wrote itself).
                report.page == null && sameOrigin(origin, top) -> report
                // The address is the frame's word too: another site's isn't believed.
                else -> report.copy(page = origin?.toHttpUrlOrNull()?.toString())
            }
        }

        private fun sameOrigin(origin: String?, url: String?): Boolean {
            val a = origin?.toHttpUrlOrNull() ?: return false
            val b = url?.toHttpUrlOrNull() ?: return false
            return a.scheme == b.scheme && a.host == b.host && a.port == b.port
        }

        /** The hook's message (a JSON object), or null for anything else. */
        fun parse(message: String?): PageReport? {
            if (message == null) return null
            val most = when {
                message.startsWith("{\"k\":\"t\"") -> MAX_TEXT_MESSAGE
                message.startsWith("{\"k\":\"f\"") -> MAX_FORM_MESSAGE
                else -> MAX_MESSAGE
            }
            if (message.length > most) return null
            return try {
                val obj = Json.parseToJsonElement(message) as? JsonObject ?: return null
                fun text(name: String) = (obj[name] as? JsonPrimitive)?.contentOrNull
                val url = text("u")?.takeIf { it.startsWith("https://") || it.startsWith("http://") || text("k") == "t" } ?: return null
                val kind = when (text("k")) {
                    "m" -> Kind.MANIFEST
                    "v" -> Kind.MEDIA
                    "u" -> Kind.LINK
                    "p" -> Kind.PLAYING
                    "t" -> Kind.TEXT
                    "f" -> Kind.FORM
                    "w" -> Kind.WINDOW
                    "a" -> Kind.ADVERT
                    else -> return null
                }
                PageReport(
                    kind = kind,
                    url = url,
                    page = text("p")?.takeIf { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) },
                    type = text("t")?.takeIf { it.isNotEmpty() },
                    length = text("n")?.toDoubleOrNull()?.toLong()?.takeIf { it >= 0 },
                    status = text("s")?.toDoubleOrNull()?.toInt() ?: 0,
                    ranged = text("r") == "1",
                    text = text("x"),
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}

/**
 * The page's side of finding its videos. A player such as hls.js or dash.js fetches its playlist
 * and pieces with fetch or XHR, often from addresses that say nothing ("/api/stream/42"); only the
 * answers show what they are, and a request (all the WebView reports) has no answer. A script that
 * runs at document start in every frame wraps fetch and XHR and reports, through a web message
 * listener:
 * - a playlist: an answer typed as one, or whose first bytes are `#EXTM3U` / `<MPD`;
 * - a video or audio answer, with its type, length and status, and whether it was a byte range
 *   (a piece of a stream is small and whole; a part of a file is a range);
 * - media addresses inside a JSON or text answer (a player's settings, an API's answer), as yt-dlp
 *   finds them in a page;
 * - the videos an ad server's answer (VAST) names, so that an advert isn't taken for the page's video;
 * - a `<video>` that begins to play, so a player in another site's frame, which the page's scan
 *   can't look into, is known to have played;
 * - a playlist with no address to read it from: written in one of the frame's scripts, put together
 *   by its player (a `blob:`), or the answer to more than a plain GET;
 * - the media addresses the frame's `<video>`s and scripts name, so another site's player is found
 *   before it plays;
 * - a form sent with POST, unless it has a password or a file in it, and the address a window is
 *   opened for: a download, or a window that was blocked, may follow.
 * Media answers are never read (their headers say enough); text ones only when small, and at most
 * their first 2 MB (an answer of unknown length can be a stream that never ends, which a copy read
 * to its end would keep in memory); a stream of events (server-sent, NDJSON) not at all. The page
 * sees no difference. Where the WebView lacks either feature nothing is installed, and requests
 * and the page's scan still find what they can.
 */
object StreamHook {
    private const val CHANNEL = "tailraceStreams"

    /** Installs the hook on [view] before it loads anything; [onReport] gets what it saw (main thread). */
    fun install(view: WebView, onReport: (PageReport) -> Unit) {
        // Both or neither: a script that reports to no listener would be work for nothing.
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        runCatching {
            WebViewCompat.addWebMessageListener(view, CHANNEL, setOf("*")) { from, message, origin, isMainFrame, _ ->
                PageReport.heard(message.data, origin.toString(), isMainFrame, from.url)?.let(onReport)
            }
            WebViewCompat.addDocumentStartJavaScript(view, SCRIPT, setOf("*"))
        }
    }

    /** The page side: see the class comment. Reports each thing once per frame. */
    internal const val SCRIPT = """(function(){
if(window.__tailraceHook)return;window.__tailraceHook=true;
var port=window.tailraceStreams;if(!port)return;var seen={},count=0;
function abs(u){try{return new URL(u,location.href).href;}catch(e){return null;}}
function post(k,u,o){u=abs(u);if(!u||!/^https?:/.test(u)||u.length>4000)return;var id=k+u;if(seen[id]||count>2000)return;seen[id]=1;count++;
o=o||{};o.k=k;o.u=u;o.p=location.href;try{port.postMessage(JSON.stringify(o));}catch(e){}}
function typed(t){return /mpegurl|dash\+xml/i.test(t||'');}
function media(t){return /^(video|audio)\//i.test(t||'');}
var MEXT=/\.(mp4|webm|mkv|mov|m4v|m4a|mp3|aac|ogg|oga|ogv|opus|flac|ts|m4s)(\?|#|$)/i;
function generic(t){return !t||/octet-stream/i.test(t);}
function texty(t){return !t||/^(text\/|application\/(octet-stream|xml|json|javascript|x-javascript|ld\+json|vnd\.[^;]*json)|binary\/octet-stream)/i.test(t);}
function looks(s){s=(s||'').replace(/^\uFEFF/,'').replace(/^\s+/,'');
return s.indexOf('#EXTM3U')===0||(s.charAt(0)==='<'&&s.slice(0,4000).indexOf('<MPD')>=0);}
var LINKS=/https?:(?:\\?\/){2}[^"'\s<>]+?\.(?:m3u8|mpd|mp4|webm|m4v|mov)(?:\?[^"'\s<>]*)?(?=["'\s<>,\]}]|$)/gi;
function scan(t){if(!/m3u8|\.mpd|\.mp4|\.webm|\.m4v|\.mov/i.test(t))return;LINKS.lastIndex=0;var m,n=0;
while((m=LINKS.exec(t))&&n<30){n++;post('u',m[0].replace(/\\\//g,'/').replace(/\\u0026/gi,'&').replace(/&amp;/g,'&'));}}
function vast(t){return t.charAt(0)==='<'&&/<(VAST|(vmap:)?VMAP)[\s>]/i.test(t.slice(0,2000));}
function adverts(t){if(!/<MediaFile\b/i.test(t))return;t=t.replace(/\\[nrt]/g,' ').replace(/\\\//g,'/').replace(/\\u0026/gi,'&');
var re=/<MediaFile\b[^>]*>\s*(?:<!\[CDATA\[)?\s*(https?:[^\]<\s]+)/gi,m,n=0;while((m=re.exec(t))&&n++<60)post('a',m[1].replace(/&amp;/g,'&'));}
var LIMIT=2000000,texts=0,told={};
function text(t,u){if(!t||t.length>LIMIT||texts>=60)return;t=t.replace(/^\uFEFF/,'').replace(/^\s+/,'');
var id=(u||'')+'|'+t.length+t.slice(0,300)+t.slice(-300);if(told[id])return;told[id]=1;texts++;
try{port.postMessage(JSON.stringify({k:'t',u:u||'',x:t,p:location.href}));}catch(e){}}
function answered(u,status,ct,len,ranged,body,how){
if(!u)return;var n=parseInt(len||'-1',10),plain=/^https?:/i.test(u)&&/^(get)?$/i.test(how||'');
if(typed(ct)){if(plain)post('m',u);else body(function(t){if(looks((t||'').slice(0,4096)))text(t,u);});return;}
if(media(ct)||(generic(ct)&&MEXT.test(u))){post('v',u,{t:ct||'',n:isNaN(n)?-1:n,s:status,r:(ranged||status===206)?1:0});return;}
if(!texty(ct)||n>LIMIT||/event-stream|ndjson|jsonl|jsonlines/i.test(ct||''))return;if(n<0&&!/json|text|javascript|xml|mpegurl/i.test(ct||''))return;
body(function(t){if(!t)return;t=t.slice(0,LIMIT);if(looks(t.slice(0,4096))){if(plain)post('m',u);else text(t,u);}else{var x=t.replace(/^\uFEFF?\s+/,'');adverts(x);if(!vast(x))scan(t);}});}
function hasRange(h){try{if(!h)return false;if(typeof h.get==='function')return !!h.get('range');
if(Array.isArray(h))return h.some(function(x){return /^range$/i.test(x[0]);});
for(var k in h)if(/^range$/i.test(k))return true;}catch(e){}return false;}
function capped(c,done){var b=c.body;if(!b||!b.getReader){c.text().then(done,function(){});return;}
var rd=b.getReader(),dec=new TextDecoder(),out='',n=0;
function pump(){rd.read().then(function(x){if(x.done){done(out+dec.decode());return;}n+=x.value.length;out+=dec.decode(x.value,{stream:true});
if(n>=LIMIT){rd.cancel().catch(function(){});done(out);return;}pump();},function(){});}pump();}
document.addEventListener('playing',function(e){try{var v=e.target;if(!v||!v.videoWidth||count>2000)return;
var u=v.currentSrc||'';if(!/^https?:/.test(u))u=location.href;if(!/^https?:/.test(u)||u.length>4000)return;
count++;port.postMessage(JSON.stringify({k:'p',u:u,p:location.href}));}catch(x){}},true);
var f=window.fetch;
if(f){window.fetch=function(input,init){var p=f.apply(this,arguments);
var ranged=hasRange(init&&init.headers)||hasRange(input&&input.headers);
p.then(function(r){try{answered(r.url,r.status,r.headers.get('content-type'),r.headers.get('content-length'),ranged,
function(done){capped(r.clone(),done);},(init&&init.method)||(input&&input.method));}catch(e){}},function(){});return p;};}
var X=window.XMLHttpRequest&&XMLHttpRequest.prototype;
if(X){var open=X.open,send=X.send,setH=X.setRequestHeader;
X.open=function(m,u){this.__dtUrl=u;this.__dtHow=m;this.__dtRange=false;return open.apply(this,arguments);};
X.setRequestHeader=function(n){if(/^range$/i.test(n))this.__dtRange=true;return setH.apply(this,arguments);};
X.send=function(){var x=this;x.addEventListener('load',function(){try{
var ct=x.getResponseHeader('content-type'),u=x.responseURL||x.__dtUrl;
answered(u,x.status,ct,x.getResponseHeader('content-length'),x.__dtRange,function(done){var t=x.responseType;
if(t===''||t==='text')done(x.responseText||'');
else if(t==='json'){try{done(JSON.stringify(x.response));}catch(e){}}
else if(t==='arraybuffer'&&x.response){var b=new Uint8Array(x.response,0,Math.min(4096,x.response.byteLength)),s='';
for(var i=0;i<b.length;i++)s+=String.fromCharCode(b[i]);if(looks(s))done(new TextDecoder().decode(x.response));}},x.__dtHow);
}catch(e){}},{once:true});return send.apply(this,arguments);};}
var UL=window.URL,make=UL&&UL.createObjectURL,line=Promise.resolve();
if(make&&window.Blob){UL.createObjectURL=function(b){var a=make.apply(this,arguments);try{if(b instanceof Blob&&b.size>6&&b.size<=LIMIT&&(typed(b.type)||texty(b.type))){
line=line.then(function(){return b.slice(0,4096).text();}).then(function(h){if(looks(h))return b.text().then(function(t){text(t,a);});}).catch(function(){});}}catch(e){}return a;};}
var read=window.WeakSet?new WeakSet():null;
function written(t){return t.replace(/["']\s*\+\s*["']/g,'').replace(/\\r/g,'').replace(/\\n/g,'\n').replace(/\\\//g,'/').replace(/\\u0026/gi,'&').replace(/\\(["'`])/g,'$1');}
function own(){if(!read)return;try{document.querySelectorAll('script:not([src])').forEach(function(s){if(read.has(s))return;var t=s.textContent||'';if(t.length<20)return;read.add(s);if(t.length>3000000)return;
if(window!==window.top)scan(t);if(t.indexOf('#EXTM3U')<0)return;
var m,n=0,re=/#EXTM3U[\s\S]*?#EXT-X-ENDLIST/g,whole=/(?:`\s*(#EXTM3U[^`]*)`|"(#EXTM3U(?:[^"\\\n]|\\[\s\S])*)"|'(#EXTM3U(?:[^'\\\n]|\\[\s\S])*)')/g;
while((m=whole.exec(t))&&n<40){var one=written(m[1]||m[2]||m[3]);if(one.length>20){n++;text(one,'');}}
if(!n)while((m=re.exec(t))&&n++<40)text(written(m[0]),'');});
if(window!==window.top)document.querySelectorAll('video,video source').forEach(function(v){var u=v.currentSrc||v.src||v.getAttribute('data-src');if(u)post('u',u);});}catch(e){}}
document.addEventListener('DOMContentLoaded',own);window.addEventListener('load',function(){own();setTimeout(own,2000);});
document.addEventListener('click',function(){setTimeout(own,1500);},true);
var FE=window.HTMLFormElement&&Object.getOwnPropertyDescriptor(HTMLFormElement.prototype,'elements');
function secret(f){var all=FE?FE.get.call(f):f.querySelectorAll('input');
for(var i=0;i<all.length;i++){var x=all[i];if(x.type==='password'||x.type==='file'||/password|one-time-code|^cc-| cc-/i.test(x.autocomplete||''))return true;}return false;}
function sent(f,by){try{if(!f||f.nodeName!=='FORM')return;function at(n){return (by&&by.getAttribute&&by.getAttribute('form'+n))||f.getAttribute(n)||'';}
if(at('method').toLowerCase()!=='post')return;var e=at('enctype').toLowerCase();if(e&&e!=='application/x-www-form-urlencoded')return;
if(secret(f))return;var d;try{d=by?new FormData(f,by):new FormData(f);}catch(x){d=new FormData(f);}
var q=new URLSearchParams();d.forEach(function(v,k){if(typeof v==='string')q.append(k,v);});var b=q.toString(),u=abs(at('action')||location.href);
if(b.length<=65536&&u&&/^https?:/.test(u))port.postMessage(JSON.stringify({k:'f',u:u,x:b,p:location.href}));}catch(e){}}
[true,false].forEach(function(first){window.addEventListener('submit',function(e){sent(e.target,e.submitter);},first);});
var F=window.HTMLFormElement&&HTMLFormElement.prototype,fs=F&&F.submit;if(fs)F.submit=function(){sent(this);return fs.apply(this,arguments);};
var wo=window.open,opened=0;if(wo)window.open=function(u){try{var a=u&&abs(String(u));if(a&&/^https?:/.test(a)&&a.length<4000&&opened++<200)port.postMessage(JSON.stringify({k:'w',u:a,p:location.href}));}catch(e){}return wo.apply(this,arguments);};
})();"""
}
