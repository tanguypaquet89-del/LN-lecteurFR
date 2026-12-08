# ProGuard & R8 Configuration for LN lecteurFR

# Application data models, Room entities, backups & dynamic parsers
-keep class com.nahrahviing.lecteurnovel.data.model.** { *; }
-keep class com.nahrahviing.lecteurnovel.data.local.** { *; }
-keep class com.nahrahviing.lecteurnovel.data.backup.** { *; }
-keep class com.nahrahviing.lecteurnovel.data.epub.** { *; }
-keep class com.nahrahviing.lecteurnovel.data.network.parsers.dynamic.** { *; }
-keep class com.nahrahviing.lecteurnovel.data.translation.** { *; }
-keep class dev.ffmpegkit.llama.** { *; }
-dontwarn dev.ffmpegkit.llama.**
-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}

# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.SerializationKt
-keepclassmembers class kotlinx.serialization.json.** { *; }
-keepclassmembers class * {
    *** Companion;
}
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}

# Room Database
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**
-keep class androidx.room.RoomDatabase { *; }

# Jsoup
-keep public class org.jsoup.** { public *; }
-dontwarn org.jsoup.**

# Google API Client & Google Drive
-keep class com.google.api.services.drive.** { *; }
-keep class com.google.api.client.** { *; }
-dontwarn com.google.api.client.**
-dontwarn com.google.api.services.drive.**
-keepclassmembers class * {
    @com.google.api.client.util.Key <fields>;
}

# Google Play Services Auth
-keep class com.google.android.gms.auth.** { *; }
-dontwarn com.google.android.gms.**

# Hilt & Dependency Injection
-keep class * extends dagger.hilt.internal.GeneratedComponent
-keep class androidx.hilt.work.** { *; }

# WorkManager
-keep class * extends androidx.work.Worker { *; }
-keep class * extends androidx.work.ListenableWorker { *; }
