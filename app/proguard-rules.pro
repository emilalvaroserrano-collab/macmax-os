# Compile-time annotations referenced by Tink (security-crypto); absent at runtime by design.
-dontwarn com.google.errorprone.annotations.**

# Looked up by name from native code.
-keep class com.k2fsa.sherpa.onnx.** { *; }

# Started by name in Shizuku's process.
-keep class com.maxos.app.access.PowerService { public <init>(...); }
