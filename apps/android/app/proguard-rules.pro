# R8 rules for the release build. Libraries (Retrofit, OkHttp, Moshi, Media3,
# ZXing) ship their own consumer rules; this file covers only our code.

# The generated API client reads and writes JSON through Moshi's reflective
# KotlinJsonAdapterFactory. Keep its models and the separate pairing storage
# models so JSON names and previously saved pairings survive shrinking.
-keep class com.ensignenterprises.audio.api.** { *; }
-keep class com.ensignenterprises.audio.connection.StoredPairing { *; }
-keep class com.ensignenterprises.audio.connection.RemoteConnection { *; }
-keep class com.ensignenterprises.audio.connection.PendingApproval { *; }
-keep class kotlin.Metadata { *; }
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,Signature,InnerClasses,EnclosingMethod

# The tailcat bridge (transport/, built by gomobile) calls into these Java
# classes and members from native code, which R8 can't see.
-keep class go.** { *; }
-keep class com.ensignenterprises.audio.transport.** { *; }

# Crash stack traces stay readable with the mapping file R8 writes next to the
# bundle; keep line numbers but hide the original source file names.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
