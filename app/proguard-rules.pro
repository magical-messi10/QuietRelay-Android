# Quiet Relay R8 keep rules (1.0.0)
# Preserve enum constant names and valueOf()/values() for persisted SharedPreferences / JSON settings:
# Mode, FilterMode, RelayTarget, PhoneState, ObservedTarget, StatsPeriod, AppIconChoice, ProfileKind, SourceLimit.
-keepnames enum app.quietrelay.android.**
-keepclassmembers enum app.quietrelay.android.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Preserve readable crash stacktraces (keep mapping.txt archived alongside each signed APK).
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# AndroidManifest entry points are kept automatically by aapt2; double-checked here defensively.
-keep public class app.quietrelay.android.QuietRelayApp
-keep public class app.quietrelay.android.MainActivity
-keep public class app.quietrelay.android.PhoneStateReceiver
-keep public class app.quietrelay.android.RelayRecoveryReceiver
-keep public class app.quietrelay.android.RetentionJob
-keep public class app.quietrelay.android.RelayHealthJob
-keep public class app.quietrelay.android.RelayNotificationListener
