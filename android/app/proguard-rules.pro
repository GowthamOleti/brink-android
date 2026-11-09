-keepclassmembers class club.cred.brink.BrinkWebBridge {
    @android.webkit.JavascriptInterface <methods>;
}

# Google Cast reads the options provider by name from manifest meta-data.
-keep class androidx.media3.cast.DefaultCastOptionsProvider { <init>(); }
