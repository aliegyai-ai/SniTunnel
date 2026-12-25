# قواعد R8 لـ SNI Tunnel
# الهدف: نشيل الكود اللي مش مستخدم بس، من غير ما نكسر أي حاجة بتتنادى بالاسم (reflection / JNI).

# من غير تغيير الأسماء — عشان سجل الأخطاء جوه التطبيق يفضل مقروء
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,Signature,*Annotation*,InnerClasses,EnclosingMethod

# كود التطبيق نفسه محفوظ كله (صغير) — فيه أسماء enums وكلاسات بتتقري بالاسم من JSON والـ Intents.
# المكسب الحقيقي من R8 بييجي من المكتبات.
-keep class com.redteam.snitunnel.** { *; }
-keepclassmembers enum * { *; }

# ⚠️ سبب انهيار 2.49.0 و2.59.0 (problems.md #8): lifecycle-runtime-compose 2.8 بيجيب LocalLifecycleOwner
# من Compose UI 1.6 بالـ reflection (getLocalLifecycleOwner)، وR8 بيشيل الدالة فـ NavHost بيقع.
-keep class androidx.compose.ui.platform.AndroidCompositionLocals_androidKt { *; }
-keep class androidx.lifecycle.compose.LocalLifecycleOwnerKt { *; }

# JNI: مكتبة hev-socks5-tunnel بتدوّر على الكلاس والدوال دي بالاسم
-keep class com.redteam.snitunnel.tun2socks.TProxyService { *; }
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }

# BouncyCastle: الـ Provider بيحمّل الخوارزميات بأسماء الكلاسات (reflection)
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.jce.provider.** { *; }
# 2.96: مزوّد ما بعد الكمّي (BouncyCastlePQCProvider) اتشال من هنا — التطبيق وsshj 0.38 مابيستخدموهوش،
# وR8 كان مجبر يسيب ~1550 كلاس منه. (لو رجعنا لخوارزمية kex ما بعد الكمّي في SSH رجّع القاعدة دي.)
-dontwarn org.bouncycastle.**

# SSHJ + EdDSA: بيدوّروا على الـ providers والخوارزميات بالاسم
-keep class net.schmizz.sshj.** { *; }
-keep class com.hierynomus.** { *; }
-keep class net.i2p.crypto.eddsa.** { *; }
-dontwarn net.schmizz.**
-dontwarn com.hierynomus.**
-dontwarn net.i2p.crypto.eddsa.**

# SLF4J 1.7: بيلاقي الـ binding بالاسم (org.slf4j.impl.StaticLoggerBinder)
-keep class org.slf4j.impl.** { *; }
-dontwarn org.slf4j.**

# مكتبات اختيارية بيشير لها OkHttp / غيره ومش موجودة على أندرويد
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn javax.naming.**
-dontwarn sun.security.**
-dontwarn com.jcraft.jzlib.**

# OkHttp / Okio
-dontwarn okhttp3.internal.platform.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
# ZXing: CaptureActivity بتتفتح من الـ manifest
-keep class com.journeyapps.barcodescanner.** { *; }

# 2.99.75: Tor وSnowflake — بيتنادوا من JNI/Go بالاسم
-keep class org.torproject.jni.** { *; }
-keep class net.freehaven.tor.control.** { *; }
-keep class IPtProxy.** { *; }
-keep class go.** { *; }
