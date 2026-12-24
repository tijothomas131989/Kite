# R8 rules for the release build (D41).
# One JNI bridge of our own (the Rust world core, D58); no Filament and no
# reflection. kotlinx-serialization needs help: it looks up generated serializers by name.

-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Our @Serializable classes (report, stores) and their generated serializers.
-keep,includedescriptorclasses class app.kite.probe.**$$serializer { *; }
-keepclassmembers class app.kite.probe.** { *** Companion; }
-keepclasseswithmembers class app.kite.probe.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Readable crash stack traces: keep line numbers, hide the source file name.
-keepattributes SourceFile, LineNumberTable
-renamesourcefileattribute SourceFile

# Field report 1: exception names showed as "q" in the logs. Keep the names of
# every exception class (code is still shrunk), so a log says what went wrong.
-keepnames class * extends java.lang.Throwable

# Rust world core (D58): core/src/jni.rs finds these by their exact class and method names.
-keep class app.kite.probe.data.world.WorldNative {
    native <methods>;
}

# LiteRT GPU runtime (D104): its native side reaches these classes by name.
-keep class org.tensorflow.lite.gpu.** { *; }
