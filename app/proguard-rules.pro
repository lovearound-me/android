# kotlinx.serialization keeps what it needs through its own rules.
-keepattributes *Annotation*, InnerClasses

# Espressif's provisioning library says its link is up on an EventBus,
# which finds the listener's method by its annotation (BoardLink.kt).
-keepclassmembers class * {
    @org.greenrobot.eventbus.Subscribe <methods>;
}
-keep enum org.greenrobot.eventbus.ThreadMode { *; }
# Its messages are protobuf-lite, read by field name.
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite { <fields>; }
# Its QR scanner is not used, and its camera and ML libraries are left out.
-dontwarn androidx.camera.**
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.vision.**
-dontwarn com.budiyev.android.codescanner.**
-dontwarn androidx.preference.**
