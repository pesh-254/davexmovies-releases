# ── kotlinx.serialization ─────────────────────────────────────────────
# Keep generated serializers for our DTOs (the API layer depends on them).
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers @kotlinx.serialization.Serializable class * {
    static **$* *;
}
-keepclassmembers class *$$serializer {
    *;
}
-keepclassmembers class * {
    static **$Companion *;
}
-keepclassmembers class **$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class *
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}

# ── Retrofit ──────────────────────────────────────────────────────────
-keepattributes Signature, Exceptions
-keep,allowobfuscation,allowshrinking interface com.davex.movies.data.remote.ApiService
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}
-dontwarn retrofit2.**
-dontwarn javax.annotation.**

# ── OkHttp / Okio ─────────────────────────────────────────────────────
-dontwarn okhttp3.**
-dontwarn okio.**
-dontnote okhttp3.internal.**
-keepclassmembers class okhttp3.internal.platform.** { *; }

# ── Coil ──────────────────────────────────────────────────────────────
-dontwarn coil.**
