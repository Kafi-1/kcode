# Kafi IPTV proguard rules. Minify is disabled by default, these are safe keeps.
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Room generated code
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep @androidx.room.Entity class *

# Kotlin metadata
-keepattributes *Annotation*, InnerClasses, Signature
