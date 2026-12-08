# 11-7: moved from app-android/proguard-rules.pro with the runtime.
# libonnxruntime4j_jni.so resolves ONNX Runtime classes, constructors and
# fields by their original JNI names (FindClass "ai/onnxruntime/OrtException",
# TensorInfo, NodeInfo, OnnxMap, OnnxJavaType, ...). The AAR ships no consumer
# rules, so renaming or shrinking them makes the first native error (including
# a cancelled detection/contour/tracking run) abort the process.
-keep class ai.onnxruntime.** { *; }

# shared's CpuInferenceBackends finds the runtime by this name and makes it with
# the no-argument constructor.
-keep class com.valoser.futacha.aiort.AiOrtEntry { public <init>(); }
