# R8 rules beyond what the libraries ship (Compose, Room, kotlinx.serialization, Coil, Ktor and Media3 carry their own).
# Optional logging backend Ktor refers to.
-dontwarn org.slf4j.**
# Readable crash traces from a minified build.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
