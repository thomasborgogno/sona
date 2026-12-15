# Called from native code (sona_demucs_jni.cpp) by name: GetMethodID(cb, "onProgress", "(F)Z").
-keep interface com.bortho.sona.processing.demucs.DemucsNative$Callback { boolean onProgress(float); }
-keep class * implements com.bortho.sona.processing.demucs.DemucsNative$Callback { boolean onProgress(float); }
