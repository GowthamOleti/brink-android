-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Tasker stores BrinkTaskerAction.name externally and parses it via valueOf().
-keepclassmembers enum club.cred.brink.BrinkTaskerAction {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    <fields>;
}

# Google Cast reads the options provider by name from manifest meta-data.
-keep class club.cred.brink.BrinkCastOptionsProvider { public <init>(); }
