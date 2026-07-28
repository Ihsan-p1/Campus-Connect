# R8 configuration for release builds.
#
# Most libraries here (Firebase, Coil, Compose) ship their own consumer rules,
# so this file only covers what R8 cannot infer on its own.

# --- Crash reports -----------------------------------------------------------
# Without these, release stack traces have no file or line numbers, which makes
# any crash report from a real device close to useless.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# --- Firestore data models ---------------------------------------------------
# DocumentSnapshot.toObject() maps documents onto these classes reflectively, by
# property name. R8 has no way to see those uses, so without this rule it
# renames the fields and every query silently returns objects with default
# values — a runtime failure that does not show up in a debug build.
#
# NOTE: update this package if the application package is ever renamed.
-keep class io.github.ihsanp1.campusconnect.data.model.** { *; }

# Firestore reads @DocumentId / @PropertyName off the models, and generic
# signatures off List<String> fields, so both have to survive shrinking.
-keepattributes Signature,RuntimeVisibleAnnotations,AnnotationDefault

# --- Cloudinary --------------------------------------------------------------
# The upload SDK instantiates its strategy classes by name.
-keep class com.cloudinary.** { *; }
-dontwarn com.cloudinary.**

# --- Kotlin ------------------------------------------------------------------
-dontwarn kotlinx.coroutines.**
