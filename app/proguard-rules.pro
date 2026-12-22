# Keep Parcelable / DialogFragment arguments and Camera2 callbacks
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keep class com.bibicam.app.processing.FlatFieldProfile { *; }
-keep class com.bibicam.app.processing.FlatFieldSliders { *; }
-keep class com.bibicam.app.processing.BibiCamToneProfile { *; }
-keep class com.bibicam.app.processing.TonePreset { *; }
-keep class com.bibicam.app.storage.MediaItem { *; }
-dontwarn androidx.exifinterface.**
