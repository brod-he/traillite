# AMap uses JNI callbacks and reflective resource lookup.
-keep class com.amap.api.maps.** { *; }
-keep class com.amap.api.mapcore.** { *; }
-keep class com.autonavi.amap.** { *; }
-keep class com.autonavi.base.** { *; }
-keep class com.autonavi.jni.** { *; }
-keep class com.amap.api.col.** { *; }
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod
# Optional positioning components of the combined SDK. The app uses Android GPS only.
-dontwarn com.amap.ams.gnss.GnssSoftLocator
-dontwarn net.jafama.FastMath
