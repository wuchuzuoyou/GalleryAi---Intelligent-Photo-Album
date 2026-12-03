# Add project specific ProGuard rules here.
# ONNX Runtime native bindings
-keep class ai.onnxruntime.** { *; }
# 模型数据类保留(composition 模块的 consumer-rules 已包含,这里兜底)
-keep class com.galleryai.composition.model.** { *; }

# ML Kit(人脸检测/图像标注):
# AGP 9 的新 R8 迁移后 ML Kit 的 consumer rules 未生效,公开类被重命名
# (实测 InputImage -> ij1),其内部按类名反射/校验的路径随即抛
# "getClass() on null"(人脸检测 zzmj 构造函数)。显式全量保留。
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_** { *; }
-keep class com.google.android.gms.internal.vision.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**
