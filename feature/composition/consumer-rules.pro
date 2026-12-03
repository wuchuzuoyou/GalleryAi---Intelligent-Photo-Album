# ONNX Runtime native bindings
-keep class ai.onnxruntime.** { *; }
# 模型数据类通过反射无引用,保守起见保留字段名
-keep class com.galleryai.composition.model.** { *; }
