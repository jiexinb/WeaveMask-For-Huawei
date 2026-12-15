# Parcelable
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}

# Kotlin
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
	public static void check*(...);
	public static void throw*(...);
}
-assumenosideeffects class java.util.Objects {
    public static ** requireNonNull(...);
}
-assumenosideeffects public class kotlin.coroutines.jvm.internal.DebugMetadataKt {
   private static ** getDebugMetadataAnnotation(...) return null;
}

# Stub
-keep class io.github.seyud.weave.core.App { <init>(java.lang.Object); }
-keepclassmembers class androidx.appcompat.app.AppCompatDelegateImpl {
  boolean mActivityHandlesConfigFlagsChecked;
  int mActivityHandlesConfigFlags;
}

# Strip Timber verbose and debug logging
-assumenosideeffects class timber.log.Timber$Tree {
  public void v(**);
  public void d(**);
}

# Wire protobuf
-keep class com.squareup.wire.** { *; }

# kotlinx.serialization: full mode strips the $serializer companion fields that
# are resolved reflectively via the generated SerializerKt. Keep them explicitly
# so release builds using R8 full mode don't crash on JSON decode.
-keepattributes *Annotation*, InnerClasses, Signature
-keepclasseswithmembers class **$$serializer {
    *** INSTANCE;
}
-if class * {
    @kotlinx.serialization.Serializable *;
}
-keep class <1>$$serializer { *; }
-keepnames class **$$serializer

# With R8 full mode generic signatures are stripped for classes that are not
# kept. Suspend functions are wrapped in continuations where the type argument
# is used.
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation

-dontwarn org.junit.**
-dontwarn org.apache.**
