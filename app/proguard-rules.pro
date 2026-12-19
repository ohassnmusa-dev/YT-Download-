# Required by NewPipe Extractor's Rhino-based YouTube player JavaScript handling.
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-dontwarn org.mozilla.javascript.tools.**
