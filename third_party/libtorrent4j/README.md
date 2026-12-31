# libtorrent4j's native library, with a thread-safe OpenSSL

The app's torrents run on libtorrent4j 2.1.0-39 (MIT) with libtorrent (BSD 3-Clause) and OpenSSL
3.5.5 (Apache License 2.0) inside. Its Java part comes from Maven Central; the native part is built
here, by `build.sh`, because the published one crashes.

**Why.** The published library's OpenSSL is configured with `no-threads`: its locks do nothing and
its reference counts are plain additions. libtorrent hashes on several threads at once, and in
OpenSSL 3 each hash takes and gives back a reference to one shared SHA-1. Two threads at once lose a
count, the shared object is freed while in use, and the next hash reads freed memory. On phones with
memory tagging on (a Pixel with GrapheneOS or Advanced Protection) that is an instant crash
(`SEGV_MTESERR`); elsewhere it is silent damage or a rare crash.

The published library also asks for functions that came with Android 9, so Android 8 doesn't load it, and
its OpenSSL is built for processors with AES instructions, which a few old 64-bit ones don't have.

**What differs.** OpenSSL is configured with `threads`, and without `+crypto`: it finds out as it runs what
the processor can do. All of it is built for Android 8 (API 26), with Boost's own aligned allocation in
place of the one Android 8 lacks (`BOOST_ASIO_DISABLE_STD_ALIGNED_ALLOC`). `build.sh` checks that nothing
newer is asked for. The sources (libtorrent4j da7d240, libtorrent
24a3adf), Boost 1.90.0, NDK r29 and the other flags that shape the code are the published build's.

**Updating.** Check `OPENSSL_NO_OPTS` in libtorrent4j's `.github/workflows/android.yml`: once it no
longer has `no-threads`, and the library loads on Android 8, go back to the Maven artifacts (`libtorrent4j-android-*`) and delete this
folder. Until then, change the versions in `build.sh`, run it, and use the new jars in
`app/build.gradle.kts`. `TorrentLibraryThreadsTest` (a device test) crashes with the published library.
