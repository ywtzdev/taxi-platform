# MINGALAR_RELEASE_R8_SAFE_REFLECTION_V1
# SDK 5.0.0 reflects over query, realtime and persistent cookie fields.
# Preserve that SDK rather than upgrading a working production API boundary.
-keep class io.appwrite.** { *; }
# Explicit maps are used for application wire models; preserve legacy models
# still consumed by reflection/serialization without protecting Compose UI.
-keep class com.chris.mingalarpar.models.** { *; }
-keep class com.taxi.core.models.** { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,AnnotationDefault
-keep,allowobfuscation,allowshrinking class com.google.gson.reflect.TypeToken
-keep,allowobfuscation,allowshrinking class * extends com.google.gson.reflect.TypeToken
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
# Android component / Parcelable rules and library consumer rules are supplied
# by proguard-android-optimize.txt and each library. No blanket Compose/Maps/Firebase keep.

# MINGALARPAR_RELEASE_LOGS_V1: verbose/debug/info logs are removed from release builds (less work on the
# phone, nothing internal in logcat). Warnings and errors stay for crash diagnosis. Same as Call Me.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
