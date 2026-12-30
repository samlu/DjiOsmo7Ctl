# Om7Ctl ProGuard / R8 rules
# (:om7lib ships its own keep rules via consumer-rules.pro)

# Keep FileProvider referenced by manifest
-keep class androidx.core.content.FileProvider { *; }

# Preserve line numbers for crash.log diagnostics
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
