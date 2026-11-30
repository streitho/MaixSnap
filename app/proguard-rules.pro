-keep class com.maixsnap.** { *; }
-keep class ai.onnxruntime.** { *; }
-keep class com.chaquo.python.** { *; }
-keep class com.hoho.android.usbserial.** { *; }
-keep class org.java_websocket.** { *; }
-keep class com.google.zxing.** { *; }

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

-dontwarn org.slf4j.**
-dontwarn javax.naming.**
-dontwarn java.lang.management.**
-dontwarn java.nio.file.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
