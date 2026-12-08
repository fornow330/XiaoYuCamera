# CameraX 内部大量使用反射与运行时查找，整包保留，避免 R8 删掉只在运行时引用的类
-keep class androidx.camera.** { *; }
-keep class androidx.lifecycle.** { *; }
-keep class androidx.concurrent.** { *; }
-dontwarn androidx.camera.**
-dontwarn androidx.concurrent.**
