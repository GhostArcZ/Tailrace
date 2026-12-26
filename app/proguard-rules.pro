# Navigation type-safe routes are @Serializable; kotlinx.serialization ships its own rules.

# libtorrent4j: the native library calls back into the SWIG classes by name (alerts, listeners).
-keep class org.libtorrent4j.** { *; }
-dontwarn org.libtorrent4j.**
