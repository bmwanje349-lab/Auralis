# JNI looks native methods up by their class and method names.
-keepclasseswithmembernames class com.auralis.** { native <methods>; }
# Keeps crash reports readable.
-keepattributes SourceFile,LineNumberTable
