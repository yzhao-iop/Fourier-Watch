# Keep the libxposed module entry point and everything it references.
-keep class com.fourierwatch.clock.xposed.** { *; }
-keep class io.github.libxposed.** { *; }
-keep class * extends io.github.libxposed.api.XposedModule { *; }
