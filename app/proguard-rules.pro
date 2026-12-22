# Kafi IPTV R8 rules (release build has minify + shrinkResources enabled).

# Room generated code
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep @androidx.room.Entity class *
-keep class * extends androidx.room.RoomDatabase_Impl { *; }

# Kotlin metadata
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Firebase / Play Services ship consumer rules; silence optional warnings
-dontwarn com.google.firebase.**
-dontwarn com.google.android.gms.**

# Media3 ships consumer rules; keep data-source + codec reflection points
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**