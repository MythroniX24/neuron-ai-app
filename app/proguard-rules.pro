# Neuron-AI R8 / ProGuard rules

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Core abstractions & Compose stability
-keep class com.neuron.ai.core.agent.** { *; }
-keep class com.neuron.ai.core.provider.** { *; }

# Native JNI bindings (llama.cpp, native PTY, Termux, Sherpa-ONNX, ONNX Runtime)
-keepclasseswithmembernames class * {
    native <methods>;
}
-keep class com.termux.** { *; }
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class ai.onnxruntime.** { *; }
-keep class com.neuron.ai.data.local.LocalEngineLoader { *; }
-keep class com.neuron.ai.data.local.LocalEngineLoader$** { *; }
-keep class com.neuron.ai.data.terminal.NativePtyBridge { *; }
-keep class com.neuron.ai.data.terminal.NativePtyBridge$** { *; }

# WebView JS bridges
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.neuron.ai.data.studio3d.Studio3DEngineManager$NativeJsReceiver { *; }

# Shizuku AIDL, UserService & Virtual Screen Daemon reflection
-keep class com.neuron.ai.IShizukuShellService { *; }
-keep class com.neuron.ai.IShizukuShellService$** { *; }
-keep class com.neuron.ai.data.device.ShizukuShellService { *; }
-keep class com.neuron.ai.data.device.vscreen.** { *; }
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }

# App widgets, receivers, services
-keep class com.neuron.ai.ui.widget.** { *; }
-keep class com.neuron.ai.data.db.** { *; }
-keep class org.scilab.forge.jlatexmath.** { *; }
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }

# kotlinx.serialization
-keepattributes SourceFile,LineNumberTable
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-keepclasseswithmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}

# Optional desktop/archive library refs absent on Android
-dontwarn kotlinx.coroutines.**
-dontwarn com.gemalto.jp2.**
-dontwarn java.awt.**
-dontwarn javax.swing.**
-dontwarn javax.imageio.**
-dontwarn javax.naming.**
-dontwarn javax.xml.**
-dontwarn org.slf4j.**
-dontwarn org.apache.commons.logging.**
-dontwarn org.bouncycastle.**
-dontwarn org.brotli.**
-dontwarn org.tukaani.**
-dontwarn com.github.luben.**
