-dontobfuscate
-dontoptimize
-keepattributes *
# Protoc generated classes are only used by extension code, so unused generated methods are
# removed. Lite messages read their fields by name through reflection, so fields are kept.
-keep class !app.morphe.extension.youtube.innertube.**,app.morphe.** {
  *;
}
-keepclassmembers class app.morphe.extension.youtube.innertube.** extends com.google.protobuf.GeneratedMessageLite {
  <fields>;
}
# Guava comes in whole with androidx.javascriptengine and is left to shrinking.
-keep class com.google.protobuf.** {
  *;
}
-keep class com.google.gson.** {
  *;
}
-dontwarn java.lang.reflect.AnnotatedType
-dontwarn javax.lang.model.element.Modifier
# JNI/JNA entry points and Structure fields are resolved by name at runtime.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class com.sun.jna.** { *; }
-dontwarn java.awt.**
-dontwarn com.sun.jna.**
