package com.tailrace.app.ui.browser

import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.engine.stream.StreamInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * A video file a page offers: the address, and the page (or frame) that showed it, which goes along
 * as the referrer because many hosts only serve a video to the page that embeds it.
 */
data class VideoSource(
    val url: String,
    val referer: String?,
    /** Found by reading it: a stream's manifest, whatever its address says. */
    val stream: Boolean = false,
) {
    /** The file name, or the host when the address has none. */
    val name: String get() = VideoSources.displayName(url)

    val host: String get() = url.toHttpUrlOrNull()?.host.orEmpty()
}

/**
 * What checking a video says about it, for the list of a page's videos: its best quality, how long
 * and about how big it is. [failed]: it couldn't be checked, so there is nothing more to say.
 */
data class VideoDetails(
    val quality: String? = null,
    val durationSec: Double? = null,
    val sizeBytes: Long? = null,
    /** The size is an estimate (a stream's bit rate over its length), not the file's own. */
    val approximate: Boolean = false,
    /** How high its picture is, for a file that says so. */
    val height: Int? = null,
    /** A file's pictures a second, and what they are encoded with ("H.265"), when it says so. */
    val frameRate: Double? = null,
    val codec: String? = null,
    val failed: Boolean = false,
    /** A stream's qualities and length, for the one the page's player is on (see [quality], [sizeBytes]: the best). */
    val stream: StreamInfo? = null,
    /** What the server said of a file. */
    val file: ProbeResult? = null,
)

/**
 * What the page's player is on: the offered video in it ([active], from the page's requests and
 * the video it shows), the playlist of the quality each stream's player asked for last, and the
 * height of the picture each video was last seen showing.
 */
data class Playback(
    val active: String? = null,
    val playlists: Map<String, String> = emptyMap(),
    val heights: Map<String, Int> = emptyMap(),
    /** The page's player has played, so [active] is what the user is watching rather than what a player got ready. */
    val played: Boolean = false,
)

/** Which addresses are video files a regular browser could save, and how to find them in a page. */
object VideoSources {
    private val fileExtensions = setOf("mp4", "m4v", "webm", "mkv", "mov", "ogv", "avi", "3gp")

    /** Playlists that describe a stream in pieces: no single file, so nothing to download. */
    private val streamExtensions = setOf("m3u8", "mpd", "ism", "f4m")

    private fun extension(url: String): String? = url.toHttpUrlOrNull()?.let(::extension)

    private fun extension(url: HttpUrl): String? {
        val last = url.pathSegments.lastOrNull().orEmpty()
        return last.substringAfterLast('.', "").lowercase().takeIf { it.isNotEmpty() && it.length <= 5 }
    }

    /**
     * A request made by a `<video>` or `<audio>` element: Chromium asks for media with exactly this
     * `Accept-Encoding` and a byte range, whatever the address looks like. It finds a video whose
     * address has no extension (`/v/720`), also in another site's frame, out of the page's scripts' reach.
     */
    fun isMediaLoad(headers: Map<String, String>): Boolean {
        var encoding: String? = null
        var range = false
        for ((name, value) in headers) {
            when {
                name.equals("Accept-Encoding", ignoreCase = true) -> encoding = value
                name.equals("Range", ignoreCase = true) -> range = true
            }
        }
        return range && encoding?.replace(" ", "") == "identity;q=1,*;q=0"
    }

    /** A stream's piece by its extension (`.ts`, `.m4s`, CMAF), whatever its type says. */
    fun isPieceType(url: String): Boolean = extension(url) in pieceExtensions

    private val pieceExtensions = setOf("ts", "m4s", "cmfv", "cmfa", "m4f", "aac", "m4a")

    /** An http(s) address that names a video file, by its extension: what the page's requests give us. */
    fun isVideoFileUrl(url: String): Boolean = extension(url) in fileExtensions
    fun isVideoFileUrl(url: HttpUrl): Boolean = extension(url) in fileExtensions

    /**
     * Whether a `<video>` element's source can be saved: a web address, not a stream playlist.
     * `blob:` addresses (a script feeding the player pieces) have no file behind them.
     */
    fun isSavableMediaUrl(url: String): Boolean = url.toHttpUrlOrNull()?.let(::isSavableMediaUrl) == true
    fun isSavableMediaUrl(url: HttpUrl): Boolean = extension(url) !in streamExtensions

    /**
     * Run in the page: the video's title (the page's `og:title`, which leaves out the site's name
     * that `document.title` often adds, else `document.title`), every `<video>` and its
     * `<source>`s, and the video being shown (the one playing, else the one furthest in): its
     * address (`blob:` for a script-fed player) and the height of the picture it shows now, as
     * `{"t": title, "v": [addresses], "p": {"s": address, "h": height, "on": playing, "c": seconds in, "i": which of the
     * `<video>`s}, "n": videos, "d": [what is said of each video], "i": the page's picture}`. An entry of "d" is
     * `{"u": [addresses], "n": name, "p": picture, "l": seconds, "b": fed by a script}`; those of the `<video>`s come
     * first, in the page's order. Several addresses are what one `<video>` lists as its sources: the same video. What a
     * script put in its place (an advert, before the video) has an entry of its own.
     *
     * A page that moves to another video without loading anew often leaves the names it had for the first
     * (og:title, og:image) as they were: once the address has changed, only new ones count.
     */
    const val SCAN_SCRIPT = """(function(){var r=[],st=[],md=[],lk=[],ds=[];
function abs(u){try{return new URL(u,location.href).href;}catch(e){return null;}}
function add(a,u){u=u&&abs(u);if(u&&/^https?:/.test(u)&&a.indexOf(u)<0&&a.length<60)a.push(u);}
document.querySelectorAll('video,audio').forEach(function(v){var s=v.currentSrc||v.src;if(s&&s.indexOf('blob:')!==0)add(r,s);
['data-src','data-video-src','data-source','data-hls','data-dash','data-mp4','data-url'].forEach(function(a){var x=v.getAttribute(a);if(x)add(md,x);});
v.querySelectorAll('source').forEach(function(s){var u=s.getAttribute('src')?s.src:s.getAttribute('data-src');if(!u)return;
if(/mpegurl|dash\+xml/i.test(s.type||''))add(st,u);else add(r,u);});});
function txt(x){return x?String(x).replace(/\s+/g,' ').trim().slice(0,300):'';}
function tell(o){if(ds.length<90)ds.push(o);}
function secs(x){if(typeof x==='number')return x;var m=/^P(?:(\d+)D)?T?(?:(\d+)H)?(?:(\d+)M)?(?:([\d.]+)S)?$/.exec(x||'');return m?(+m[1]||0)*86400+(+m[2]||0)*3600+(+m[3]||0)*60+(+m[4]||0):0;}
function image(x){if(Array.isArray(x))x=x[0];if(x&&typeof x==='object')x=x.url||x.contentUrl;return typeof x==='string'?abs(x):null;}
var all=document.querySelectorAll('video');
var more=[];all.forEach(function(v){var u=[],own=[],s=v.currentSrc||v.src||'';
v.querySelectorAll('source').forEach(function(x){add(own,x.getAttribute('src')||x.getAttribute('data-src'));});
var fed=s.indexOf('blob:')===0;if(!fed)add(u,s);var apart=u.length&&own.length&&own.indexOf(u[0])<0;if(!apart)own.forEach(function(x){add(u,x);});
var n=txt(v.title||v.getAttribute('data-title')||v.getAttribute('aria-label'));
if(!n&&all.length>1){var e=v.parentElement;for(var i=0;e&&i<5&&!n;i++,e=e.parentElement){if(e.querySelectorAll('video').length>1)break;
var hd=e.querySelector('figcaption,h1,h2,h3,h4');if(hd)n=txt(hd.textContent);}}
var po=v.getAttribute('poster')||v.getAttribute('data-poster');
tell({u:u,n:n,p:(po&&abs(po))||'',l:isFinite(v.duration)?v.duration:0,b:fed});if(apart)more.push({u:own,n:n,p:(po&&abs(po))||'',l:0,b:false});});more.forEach(tell);
var here=location.href.split('#')[0],sc=here+' '+document.scripts.length+'/'+document.links.length;if(window.__dtScan!==sc){window.__dtScan=sc;
document.querySelectorAll('meta[property="og:video"],meta[property="og:video:url"],meta[property="og:video:secure_url"],meta[name="twitter:player:stream"],meta[property="twitter:player:stream"]').forEach(function(m){add(md,m.content);});
function walk(o,d){if(!o||d>8||typeof o!=='object')return;if(Array.isArray(o)){o.forEach(function(x){walk(x,d+1);});return;}
if(typeof o.contentUrl==='string'){add(md,o.contentUrl);var cu=[];add(cu,o.contentUrl);tell({u:cu,n:txt(o.name),p:image(o.thumbnailUrl||o.thumbnail)||'',l:secs(o.duration),b:false});}for(var k in o){if(Object.prototype.hasOwnProperty.call(o,k)&&o[k]&&typeof o[k]==='object')walk(o[k],d+1);}}
document.querySelectorAll('script[type="application/ld+json"]').forEach(function(s){try{walk(JSON.parse(s.textContent),0);}catch(e){}});
document.querySelectorAll('a[href]').forEach(function(a){if(/\.(mp4|webm|mkv|mov|m4v|m3u8|mpd)(\?|#|$)/i.test(a.getAttribute('href')||'')){add(lk,a.href);tell({u:[a.href],n:txt(a.title||a.textContent),p:'',l:0,b:false});}});
var re=/["'](?:https?:)?(?:\\?\/){2}[^"'\s<>]+?\.(?:m3u8|mpd|mp4|webm|m4v|mov)(?:\?[^"'\s<>]*)?["']/gi,left=3000000;
document.querySelectorAll('script:not([src])').forEach(function(s){var t=s.textContent||'';if(left<=0||!t)return;left-=t.length;re.lastIndex=0;var m,n=0;
while((m=re.exec(t))&&n<40){n++;var u=m[0].slice(1,-1).replace(/\\\//g,'/').replace(/\\u0026/gi,'&');if(u.indexOf('//')===0)u=location.protocol+u;add(md,u);}});}
var m=document.querySelector('meta[property="og:title"],meta[name="og:title"],meta[name="twitter:title"]');
var og=(m&&m.content)||'';
var im=document.querySelector('meta[property="og:image"],meta[property="og:image:url"],meta[name="twitter:image"]'),pic=(im&&im.content&&abs(im.content))||'';
var was=window.__dtPage;if(!was)was=window.__dtPage={h:here,o:og,i:pic,t:document.title};
if(was.h!==here){if(og===was.o&&document.title!==was.t)og='';if(pic===was.i)pic='';}
var t=og||document.title||'';var p=null;document.querySelectorAll('video').forEach(function(v){
if(!v.videoHeight)return;var on=!v.paused&&!v.ended;if(!p||(on&&!p.on)||(on===p.on&&v.currentTime>p.c))p={s:v.currentSrc||'',h:v.videoHeight,on:on,c:v.currentTime,i:Array.prototype.indexOf.call(all,v)};});
return JSON.stringify({t:t,v:r,s:st,m:md,l:lk,p:p,n:all.length,d:ds,i:pic});})()"""

    /** Makes the next [SCAN_SCRIPT] read the page's scripts, links and metadata again, also when none were added. */
    const val FORGET_SCAN_SCRIPT = "window.__dtScan=null"

    /**
     * The video the page shows: its address (`blob:` or empty when a script feeds it), its picture's
     * height now, whether it plays, and whether it has played at all (a player that only loaded
     * its first picture says nothing about the quality the user wants).
     */
    data class Shown(
        val src: String,
        val height: Int,
        val playing: Boolean,
        val played: Boolean,
        /** Which of the page's `<video>`s it is; -1 when not known. */
        val index: Int = -1,
    )

    /** What the page says of one of its videos, at [urls]; [scriptFed]: a script feeds its player, so its address isn't there. */
    data class Said(val urls: List<String>, val about: VideoAbout, val scriptFed: Boolean = false)

    /**
     * What [SCAN_SCRIPT] found: the video's title (null when the page has none), the addresses, the
     * video shown, and how many `<video>` elements the page itself has (none: its player, if any, is
     * in another site's frame, out of reach).
     */
    data class PageScan(
        val title: String?,
        val urls: List<String>,
        val shown: Shown? = null,
        val videoCount: Int = 0,
        /** `<source>`s typed as a stream (HLS, DASH), whatever their addresses say. */
        val streams: List<String> = emptyList(),
        /**
         * Addresses the page names (og:video, twitter:player:stream, JSON-LD `contentUrl`, `data-src`
         * and the like, media addresses in its inline scripts), found again only
         * when the page has new scripts or links.
         */
        val named: List<String> = emptyList(),
        /** Media files the page only links to (`<a href>`), found again as [named] are. */
        val linked: List<String> = emptyList(),
        /** What the page says of its videos: its `<video>`s first, in order (see [Shown.index]), then the rest, found only when the page has new scripts or links. */
        val said: List<Said> = emptyList(),
        /** The picture the page shows of itself (og:image). */
        val picture: String? = null,
    )

    /**
     * What `evaluateJavascript` gives back for [SCAN_SCRIPT]: a JSON string holding the JSON
     * object. Nothing for anything else (null, an error).
     */
    fun readScan(raw: String?): PageScan {
        val none = PageScan(null, emptyList())
        if (raw.isNullOrBlank() || raw == "null") return none
        return try {
            val inner = (Json.parseToJsonElement(raw) as? JsonPrimitive)?.contentOrNull ?: return none
            val obj = Json.parseToJsonElement(inner) as? JsonObject ?: return none
            val title = (obj["t"] as? JsonPrimitive)?.contentOrNull?.let(::cleanTitle)
            val urls = (obj["v"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            val shown = (obj["p"] as? JsonObject)?.let { p ->
                val height = (p["h"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toInt() ?: 0
                if (height <= 0) {
                    null
                } else {
                    val playing = (p["on"] as? JsonPrimitive)?.contentOrNull == "true"
                    Shown(
                        src = (p["s"] as? JsonPrimitive)?.contentOrNull.orEmpty().substringBefore('#'),
                        height = height,
                        playing = playing,
                        played = playing || ((p["c"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0) > 0,
                        index = (p["i"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toInt() ?: -1,
                    )
                }
            }
            val count = (obj["n"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toInt() ?: 0
            val streams = (obj["s"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            val named = (obj["m"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            val linked = (obj["l"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            val said = (obj["d"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::readSaid) }
            PageScan(title, urls, shown, count, streams, named, linked, said, webAddress(obj["i"]))
        } catch (e: Exception) {
            none
        }
    }

    private fun readSaid(d: JsonObject): Said {
        val seconds = (d["l"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
        return Said(
            urls = (d["u"] as? JsonArray).orEmpty().mapNotNull(::webAddress),
            about = VideoAbout(
                name = (d["n"] as? JsonPrimitive)?.contentOrNull?.let(::videoName),
                picture = webAddress(d["p"]),
                durationSec = seconds?.takeIf { it.isFinite() && it > 0 },
            ),
            scriptFed = (d["b"] as? JsonPrimitive)?.contentOrNull == "true",
        )
    }

    private fun webAddress(value: JsonElement?): String? = (value as? JsonPrimitive)?.contentOrNull?.takeIf { it.toHttpUrlOrNull() != null }

    /**
     * A name for a video from what the page has beside it; null for words that name the player, the
     * button or the quality rather than the video ("Video player", "Download", "720p", "clip.mp4").
     */
    fun videoName(text: String): String? = cleanTitle(text)?.takeIf { name ->
        name.length in 3..120 && !fileName.matches(name) &&
            name.lowercase().split(betweenWords).any { word -> word.isNotEmpty() && word !in saysNothing && !numberOrQuality.matches(word) }
    }

    private val betweenWords = Regex("[^\\p{L}\\p{N}\\p{M}]+")
    private val numberOrQuality = Regex("\\d+(p\\d*|k|mb|gb|x\\d+)?")

    /** The player's, the button's and the quality's own words. */
    private val saysNothing = (
        "video videos player html html5 media audio content click here to download watch play view open now this file in link mirror source original " +
            "mp4 webm mkv mov m4v hls dash hd fhd uhd full sd high low medium mb gb kb p"
        ).split(' ').toSet()
    private val fileName = Regex("\\S+\\.[A-Za-z0-9]{2,4}")

    /**
     * Addresses of the same video as [url] in [text] (a page as the server sends it now): the same
     * place on the same server, with another query, as a signed link has once it is given out again.
     */
    fun sameIn(text: String, url: String): List<String> {
        val place = placeOf(url) ?: return emptyList()
        val name = place.substringAfterLast('/')
        if (name.isEmpty()) return emptyList()
        // Unescaped where JSON and HTML write it otherwise; only what holds the file's name is looked at.
        val plain = text.replace("\\/", "/").replace("\\u002F", "/", ignoreCase = true).replace("\\u0026", "&", ignoreCase = true).replace("&amp;", "&")
        val found = LinkedHashSet<String>()
        var at = plain.indexOf(name)
        while (at >= 0 && found.size < MAX_SAME) {
            var from = at
            while (from > 0 && at - from < MAX_ADDRESS && plain[from - 1] !in addressEnds) from--
            var to = at
            while (to < plain.length && to - at < MAX_ADDRESS && plain[to] !in addressEnds) to++
            val address = plain.substring(from, to).let { if (it.startsWith("//")) url.substringBefore("//") + it else it }
            if (address != url && placeOf(address) == place) found += address
            at = plain.indexOf(name, to.coerceAtLeast(at + 1))
        }
        return found.toList()
    }

    /** Server and path, without the query. */
    fun placeOf(url: String): String? = url.toHttpUrlOrNull()?.let { "${it.host}:${it.port}${it.encodedPath}" }

    private val addressEnds = setOf('"', '\'', '<', '>', ' ', '\n', '\r', '\t', '\\', '`')
    private const val MAX_SAME = 5
    private const val MAX_ADDRESS = 4000

    /** One line, no runs of spaces, not endless; null when nothing is left. */
    fun cleanTitle(title: String): String? =
        title.replace(WHITESPACE_REGEX, " ").trim().take(MAX_TITLE).trim().takeIf { it.isNotEmpty() }

    private val WHITESPACE_REGEX = Regex("\\s+")
    private const val MAX_TITLE = 200

    /**
     * The name of a stream's piece rather than of a video: `init.mp4`, `seg-12.mp4`, `chunk_3.mp4`,
     * `video-frag5.mp4`. Only for files a script fetched: a page naming such a file means it.
     */
    fun looksLikePiece(url: String): Boolean {
        val name = url.toHttpUrlOrNull()?.pathSegments?.lastOrNull { it.isNotEmpty() }?.substringBeforeLast('.')?.lowercase() ?: return false
        return pieceName.containsMatchIn(name)
    }

    private val pieceName = Regex("(^|[-_.])(init|seg|segment|chunk|frag|fragment)([-_.]|\\d|$)")

    fun displayName(url: String): String {
        val parsed = url.toHttpUrlOrNull() ?: return url
        return parsed.pathSegments.lastOrNull { it.isNotBlank() } ?: parsed.host
    }
}
