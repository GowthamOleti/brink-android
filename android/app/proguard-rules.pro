-keepclassmembers class club.cred.brink.BrinkWebBridge {
    @android.webkit.JavascriptInterface <methods>;
}

# Google Cast reads the options provider by name from manifest meta-data.
-keep class club.cred.brink.BrinkCastOptionsProvider { public <init>(); }
