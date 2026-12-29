# R8 rules for the release build. The libraries (kotlinx.serialization, OkHttp, Media3, Compose) ship their own.

# The generated API client's models are read with kotlinx.serialization: keep their serializers.
-keep,includedescriptorclasses class dev.jssoriao.worshiphub.api.models.**$$serializer { *; }
-keepclassmembers class dev.jssoriao.worshiphub.api.models.** {
    *** Companion;
}
-keepclasseswithmembers class dev.jssoriao.worshiphub.api.models.** {
    kotlinx.serialization.KSerializer serializer(...);
}
# The app's own saved answers (account, churches, songs, services).
-keep,includedescriptorclasses class dev.jssoriao.worshiphub.kit.**$$serializer { *; }
-keepclassmembers class dev.jssoriao.worshiphub.kit.** {
    *** Companion;
}
