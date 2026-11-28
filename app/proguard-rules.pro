# Room entities, DTOs & domain projections
-keep class com.lynchscreener.data.local.entity.** { *; }
-keep class com.lynchscreener.data.remote.dto.** { *; }
-keep class com.lynchscreener.domain.model.** { *; }
-keep class com.lynchscreener.data.repository.SyncSnapshot { *; }

# kotlinx.serialization @Serializable classes
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.lynchscreener.**$$serializer { *; }
-keepclassmembers class com.lynchscreener.** { *** Companion; }
-keepclasseswithmembers class com.lynchscreener.** { kotlinx.serialization.KSerializer serializer(...); }

# WorkManager workers & ViewModels
-keep class * extends androidx.work.ListenableWorker { *; }
-keep class * extends androidx.lifecycle.ViewModel { *; }

# Jsoup / OkHttp optional platform warnings
-dontwarn org.codehaus.mojo.animal_sniffer.*
-dontwarn org.conscrypt.*
-dontwarn org.bouncycastle.*
-dontwarn org.openjsse.*
