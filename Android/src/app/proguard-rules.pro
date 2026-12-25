# Keep application, manifest-declared components, and reflection-loaded classes.
-keep class com.google.ai.edge.gallery.GalleryApplication { *; }
-keep class com.google.ai.edge.gallery.MainActivity { *; }
-keep class com.google.ai.edge.gallery.GalleryFcmMessagingService { *; }
-keep class com.google.ai.edge.gallery.notifications.** { *; }
-keep class com.google.ai.edge.gallery.customtasks.xrlanguageteacher.xr.GlassesTapActivity { *; }

# Keep Gson models, enums, and @SerializedName fields (allowlist JSON, HF client, tool JSON).
-keepattributes Signature, *Annotation*, InnerClasses, EnclosingMethod
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
-keep class com.google.ai.edge.gallery.data.** { *; }
-keep class com.google.ai.edge.gallery.huggingface.** { *; }

# Keep Moshi @JsonClass generated adapters and custom-task schemas/tools.
-keepclassmembers class * {
    @com.squareup.moshi.Json <fields>;
}
-keep @com.squareup.moshi.JsonClass class * { *; }
-keep class * extends com.squareup.moshi.JsonAdapter { *; }
-keep class com.google.ai.edge.gallery.customtasks.** { *; }

# Keep ML Kit GenAI @Generable schemas loaded via Class.forName.
-keep @com.google.mlkit.genai.schema.annotations.Generable class * { *; }
-keep class * implements com.google.ai.edge.gallery.runtime.aicore.GenerableJson { *; }

# Keep Protobuf lite generated messages (Datastore & telemetry protos).
-keep class * extends com.google.protobuf.GeneratedMessageLite { *; }

# Keep MediaPipe, LiteRT, LiteRT-LM, and ML Kit JNI / native bridge classes.
-keep class com.google.mediapipe.** { *; }
-keep class com.google.ai.edge.litertlm.** { *; }
-keep class ai.onnxruntime.** { *; }
-keep class org.tensorflow.lite.** { *; }
-keep class com.google.mlkit.** { *; }
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Keep Kotlin reflection / serialization / Parcelable support if referenced by dependencies.
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}
-dontwarn kotlin.Metadata
-dontwarn okhttp3.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn io.ktor.**
-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
-dontwarn sun.misc.Unsafe
-dontwarn io.grpc.**
-dontwarn com.google.mediapipe.proto.CalculatorProfileProto$CalculatorProfile
-dontwarn com.google.mediapipe.proto.GraphTemplateProto$CalculatorGraphTemplate
