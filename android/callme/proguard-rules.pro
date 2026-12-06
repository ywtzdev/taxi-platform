# CALLMETAXI_PLAY_OPTIMIZATION_R8_RULES_V1
#
# Android Gradle Plugin, Firebase, Google Play services, Appwrite/Ktor, Coil and
# Compose publish their own consumer keep rules. Broad rules that keep entire
# third-party namespaces disable most shrinking and obfuscation, so they are
# intentionally not duplicated here.
#
# The app does not deserialize its own models by reflecting on obfuscated class
# or field names. It maps Appwrite documents explicitly and uses org.json for
# persisted/request payloads. Android manifest entry points are discovered and
# retained by R8 automatically.

# Preserve generic signatures and runtime annotations required by SDKs that
# use adapters or generated serializers.
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes RuntimeVisibleAnnotations,RuntimeInvisibleAnnotations,AnnotationDefault

# Keep native method names if a future transitive dependency registers them
# through JNI. This is narrow and does not keep ordinary Java/Kotlin code.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Keep enum value lookup contracts while still allowing enum classes to be
# renamed and optimized.
-keepclassmembers,allowoptimization,allowobfuscation enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
# CALLMETAXI_APPWRITE_REALTIME_GSON_R8_FIX_V1
#
# Appwrite SDK deserializes this model through Gson. Prevent R8 from
# removing its constructor or turning/merging it into an abstract class.
-keep,allowobfuscation class io.appwrite.models.RealtimeResponse {
    *;
}

# CALLMETAXI_APPWRITE_REALTIME_GSON_R8_FIX_V2
#
# These Appwrite realtime models are instantiated through Gson.
# Prevent R8 from removing constructors or merging these classes.
-keep,allowobfuscation class io.appwrite.models.RealtimeResponse {
    *;
}

-keep,allowobfuscation class io.appwrite.models.RealtimeResponseEvent {
    *;
}

# Gson generic type metadata
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken

# Gson annotated fields
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# CALLMETAXI_APPWRITE_QUERY_R8_FULL_KEEP_V1
#
# Appwrite Android SDK 5.0.0 query/model names are runtime serialization
# contracts. Preserve only this SDK namespace while the rest of the app stays
# optimized and obfuscated by R8.
-keep class io.appwrite.** { *; }

# CALLME_RELEASE_LOGS_V1: verbose/debug/info logs are removed from release and Testing builds (less work on the
# phone, nothing internal in logcat). Warnings and errors stay for crash diagnosis.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
