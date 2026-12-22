# =====================================================================
# JAIDI GALLERY — Complete R8 / ProGuard Keep Rules
# Preserves OCR (ML Kit), Media3, Coil, Glide, TIFF JNI, SVG,
# ViewBinding/DataBinding, WebView JS bridge, and all app classes.
# =====================================================================

# Preserve readable stack traces, annotations, and generics
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, SourceFile, LineNumberTable, Exceptions
-renamesourcefileattribute SourceFile

# Keep all JAIDI GALLERY classes, activities, decoders, and model/data classes
-keep class com.jaidigallery.app.** { *; }
-keepclassmembers class com.jaidigallery.app.MainActivity$JaidiGalleryBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Keep Parcelable, Serializable, and enum metadata
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep ViewBinding & DataBinding (safe whether enabled now or in future builds)
-keep class androidx.viewbinding.** { *; }
-keep class androidx.databinding.** { *; }
-keep class * implements androidx.viewbinding.ViewBinding { *; }
-keep class com.jaidigallery.app.databinding.** { *; }
-dontwarn androidx.viewbinding.**
-dontwarn androidx.databinding.**

# Keep Google ML Kit Text Recognition (bundled offline OCR) & Play Services
-keep class com.google.mlkit.** { *; }
-keep interface com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
-keep class com.google.android.gms.** { *; }
-keep interface com.google.android.gms.** { *; }
-dontwarn com.google.android.gms.**
-keep class com.google.android.odml.** { *; }
-dontwarn com.google.android.odml.**
-keep class com.google.android.libraries.vision.** { *; }
-dontwarn com.google.android.libraries.vision.**

# Keep Coil image loader, GIF, SVG, and video frame decoders
-keep class coil.** { *; }
-keep interface coil.** { *; }
-keepclassmembers class * implements coil.decode.Decoder$Factory { *; }
-keepclassmembers class * implements coil.fetch.Fetcher$Factory { *; }
-dontwarn coil.**

# Keep AndroidSVG classes bundled via coil-svg
-keep class com.caverock.androidsvg.** { *; }
-dontwarn com.caverock.androidsvg.**

# Keep Glide decoders (defensive safeguard if referenced transitively or added later)
-keep public class * implements com.bumptech.glide.module.GlideModule
-keep class * extends com.bumptech.glide.module.AppGlideModule {
    <init>(...);
}
-keep public enum com.bumptech.glide.load.ImageHeaderParser$** {
    **[] $VALUES;
    public *;
}
-keep class com.bumptech.glide.** { *; }
-dontwarn com.bumptech.glide.**

# Keep AndroidX Media3 / ExoPlayer classes and reflection entrypoints
-keep class androidx.media3.** { *; }
-keep interface androidx.media3.** { *; }
-keepclassmembers class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Keep SubsamplingScaleImageView (full-screen tile zoom)
-keep class com.davemorrissey.labs.subscaleview.** { *; }
-dontwarn com.davemorrissey.labs.subscaleview.**

# Keep Android-TiffBitmapFactory JNI native bridge classes & native methods
-keep class org.beyka.tiffbitmapfactory.** { *; }
-keepclasseswithmembernames class org.beyka.tiffbitmapfactory.** {
    native <methods>;
}
-dontwarn org.beyka.tiffbitmapfactory.**

# Keep AndroidX ExifInterface, Biometric, WebKit, RecyclerView, Startup
-keep class androidx.exifinterface.media.ExifInterface { *; }
-keep class androidx.biometric.** { *; }
-keep class androidx.webkit.** { *; }
-keep class androidx.recyclerview.** { *; }
-keep class androidx.startup.** { *; }
-dontwarn androidx.biometric.**
-dontwarn androidx.webkit.**

# Keep Kotlin Coroutines & OkHttp/Okio internals used by Coil
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-dontwarn kotlinx.coroutines.**
-dontwarn okhttp3.**
-dontwarn okio.**
