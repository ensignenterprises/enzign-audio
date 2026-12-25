# R8 rules for the release build. Libraries (Retrofit, OkHttp, Moshi, Media3, Coil,
# ZXing) ship their own consumer rules; this file covers our code and the gaps
# in the Spotify App Remote SDK's rules.

# The generated API client reads and writes JSON through Moshi's reflective
# KotlinJsonAdapterFactory. Keep its models and the separate pairing storage
# models so JSON names and previously saved pairings survive shrinking.
-keep class com.ensignenterprises.audio.api.** { *; }
-keep class com.ensignenterprises.audio.connection.StoredPairing { *; }
-keep class com.ensignenterprises.audio.connection.RemoteConnection { *; }
-keep class com.ensignenterprises.audio.connection.PendingApproval { *; }
-keep class com.ensignenterprises.audio.pairing.PairingIndex { *; }
-keep class com.ensignenterprises.audio.pairing.SavedPairing { *; }
-keep class com.ensignenterprises.audio.playback.LocalPlaybackCursor { *; }
-keep class com.ensignenterprises.audio.playback.LocalPlaybackTrack { *; }
-keep class com.ensignenterprises.audio.playback.StoryResume { *; }
-keep class com.ensignenterprises.audio.playback.RepeatMode { *; }
-keep class com.ensignenterprises.audio.downloads.Saved* { *; }
-keep class com.ensignenterprises.audio.reader.KeptPlace { *; }
-keep class com.ensignenterprises.audio.uploads.SavedImport { *; }
-keep class com.ensignenterprises.audio.uploads.SavedImportList { *; }

# Spotify's Web API JSON and the sealed Spotify sign-in go through the same reflective
# Moshi adapters, so their field names must survive too.
-keep class com.ensignenterprises.audio.spotify.web.** { *; }
-keep class com.ensignenterprises.audio.spotify.SpotifyTokens { *; }
-keep class com.ensignenterprises.audio.applemusic.*Json { *; }
-keep class kotlin.Metadata { *; }
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,Signature,InnerClasses,EnclosingMethod

# The tailcat bridge (transport/) and the on-device library engine
# (server/embedded), built by gomobile, call into these Java classes and
# members from native code, which R8 can't see.
-keep class go.** { *; }
-keep class com.ensignenterprises.audio.transport.** { *; }
-keep class com.ensignenterprises.audio.embedded.** { *; }

# Crash stack traces stay readable with the mapping file R8 writes next to the
# bundle; keep line numbers but hide the original source file names.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Spotify App Remote (ADR 0017) ships an optional Jackson mapper we don't use (it
# maps JSON with Gson) and refers to Spotify-internal annotations it doesn't ship.
-dontwarn com.fasterxml.jackson.databind.**
-dontwarn com.spotify.base.annotations.**

# The reader extracts PDF text without decoding JPEG 2000 images. PDFBox
# checks for the optional decoder before use. jsoup uses java.util.regex
# when its optional RE2/J implementation is absent.
-dontwarn com.gemalto.jp2.JP2Decoder
-dontwarn com.google.re2j.Matcher
-dontwarn com.google.re2j.Pattern

# The pinned ONNX Runtime Android classes are paired with our CPU native build.
-keep class ai.onnxruntime.** { *; }
