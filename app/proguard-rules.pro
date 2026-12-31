# Copyright (c) 2026 Hugo Drumond Jacob
# SPDX-License-Identifier: MIT
# BabyCam ProGuard / R8 keep rules (reserved for release builds when minification is enabled)

# Keep kotlinx.serialization serializers & Nav3 keys
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.babycam.**$$serializer { *; }
-keepclassmembers class com.babycam.** {
    *** Companion;
}
-keepclasseswithmembers class com.babycam.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep Room database implementations
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-dontwarn androidx.room.paging.**
