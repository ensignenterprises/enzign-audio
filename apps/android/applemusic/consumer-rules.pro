# MusicKit for Android ships minified, but its native code reaches its classes by name
# through JNI and JavaCPP, and Gson fills its models by reflection. R8 can see neither.
-keep class com.apple.android.music.** { *; }
-keep class com.apple.android.sdk.authentication.** { *; }
-keep class org.bytedeco.javacpp.** { *; }
-keepattributes Signature, *Annotation*, InnerClasses, EnclosingMethod
-keep,allowobfuscation,allowshrinking class com.google.gson.reflect.TypeToken
-keep,allowobfuscation,allowshrinking class * extends com.google.gson.reflect.TypeToken

# Classes the SDK refers to but never loads on Android.
-dontwarn org.apache.maven.**
-dontwarn org.slf4j.**
-dontwarn org.osgi.**
-dontwarn java.lang.management.**
-dontwarn javax.management.**
-dontwarn androidx.databinding.**
