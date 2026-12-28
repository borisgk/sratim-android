# Project-specific R8 rules for :app-mobile.
# Retrofit 2.11+, Gson 2.11+ (with @SerializedName on DTO fields), OkHttp,
# Kotlin Coroutines, Compose, and AndroidX ship embedded consumer rules.

# com.google.firebase:firebase-components:16.1.0 (transitive dep of play-services-code-scanner /
# mlkit:common) ships `-keep class * implements com.google.firebase.components.ComponentRegistrar`
# without `<init>()`, causing R8 Full Mode to strip the reflective no-arg constructor of
# CommonComponentRegistrar and VisionCommonRegistrar.
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    public <init>();
}
