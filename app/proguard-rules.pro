# Navigation type-safe routes are @Serializable; kotlinx.serialization ships its own rules.

# libtorrent4j: the native library calls back into the SWIG classes by name (alerts, listeners). What
# is written on top of them in Java is called from the app only, and goes where it isn't used.
-keep class org.libtorrent4j.swig.** { *; }
-dontwarn org.libtorrent4j.**

# OkHttp's table of international domain names stays in methods of its own. Inlined into
# toCanonicalHost, they make one long method that Android's JIT compiles wrongly while it runs
# (seen on Android 16, x86_64): the table is read as null, and the app crashes on reading an address.
-keep,allowshrinking,allowobfuscation class okhttp3.internal.idn.** { *; }
