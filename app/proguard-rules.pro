# قواعد R8 (التصغير مغلق حالياً في release؛ جاهزة عند تفعيله)
# hev: الدوال native مسجلة على هذا الكلاس بالضبط
-keep class hev.htproxy.** { *; }
# libXray/Xray-core (gomobile): go.Seq وغلاف libXray — موجودة أيضاً كقواعد consumer في الـ AAR
-keep class go.** { *; }
-keep class libXray.** { *; }
# TUIC (libherotuic.so + JNI): أسماء الدوال native والـ callback ثابتة
-keep class com.auravpn.app.tuic.** { *; }
# OpenVPN native/JNI
-keep class com.auravpn.app.openvpn.** { *; }

# Shizuku UserService: يُنشأ بالاسم الكامل داخل عملية shell
-keep class com.auravpn.app.shizuku.** { *; }
-keep class rikka.shizuku.** { *; }
