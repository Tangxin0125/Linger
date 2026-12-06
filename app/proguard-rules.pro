-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.linger.wear.**$$serializer { *; }
-keepclassmembers class com.linger.wear.** { *** Companion; }
-keepclasseswithmembers class com.linger.wear.** { kotlinx.serialization.KSerializer serializer(...); }

-keep class androidx.media3.session.** { *; }
-dontwarn androidx.media3.**

-keep class * extends androidx.room.RoomDatabase { <init>(); }

-keep class androidx.work.** { *; }
