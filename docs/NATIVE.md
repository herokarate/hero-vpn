# مكوّنات Native — hev-socks5-tunnel



> آخر تحديث/تحقق: 2026-12-12. هذا الملف هو سجل التثبيت (pin) والبصمات؛
> أي تحديث للإصدار يجب أن يحدّث هذا الملف و`NOTICES` معاً.

## ما تم دمجه

| البند | القيمة |
|---|---|
| المكوّن | hev-socks5-tunnel (tun2socks) |
| الطريق المختار | **AAR رسمي جاهز من إصدار GitHub** (لا بناء NDK محلي) |
| الإصدار | `2.21.0` (نُشر 2026-12-08) |
| المصدر | https://github.com/heiher/hev-socks5-tunnel/releases/tag/2.21.0 |
| ملف الإصدار الأصلي | `hev-socks5-tunnel.aar` |
| commit الـtag | `74a76b9eca60f34b72f333f8664d353a0c9adf20` |
| الملف عندنا | `app/libs/hev-socks5-tunnel-2.21.0.aar` (625,470 بايت) |
| الترخيص | MIT (انظر `NOTICES`) |

اخترنا الـAAR الرسمي لأنه أسرع وأوثق من تثبيت NDK وبناء المصدر محلياً:
هو ناتج CI المشروع نفسه المرفق بالإصدار الموسوم، وبصمته منشورة في
GitHub API (`digest`) وتمت مطابقتها بعد التنزيل (أدناه). البناء من
المصدر يبقى خياراً لاحقاً إن احتجنا `PKGNAME`/`CLSNAME` مخصصين أو
`minSdk` أخفض (انظر «قيد minSdk»).

## البصمات SHA-256

الملف النهائي (مطابق لبصمة `digest` المنشورة في GitHub API للإصدار):

```text
1bbdf035cf1185bcff63a3c8396b4949cff8cf385023d3f4d16dff786902ad34  hev-socks5-tunnel-2.21.0.aar
```

تحقق سريع: `cd app/libs && sha256sum -c hev-socks5-tunnel-2.21.0.aar.sha256`

محتوى الـAAR (تم فحصه بعد التنزيل):

| الملف داخل AAR | الحجم (بايت) | SHA-256 |
|---|---:|---|
| `jni/arm64-v8a/libhev-socks5-tunnel.so` | 359,920 | `1131f5b80dc3e85e90f8868077b70abfe1b9b7de6a10d3dc5c21392c48b6a703` |
| `jni/armeabi-v7a/libhev-socks5-tunnel.so` | 245,680 | `5ea69fdc1961a6e3915ab15bc75c176cea3391d599417334762c3665a58f7b28` |
| `jni/x86_64/libhev-socks5-tunnel.so` | 361,136 | `e1b2850a5e76bad81ce4260e98e5510af2198161e308269eeef1fa9142d2148d` |
| `jni/x86/libhev-socks5-tunnel.so` | 381,368 | `309d4fa4b0bb7686d8edf82cfd50e400fbd9ccf3cb7b0ecf28d430d8182f0f31` |
| `classes.jar` | 999 | `94e3baa14cd4ae0e6ad90d37f40196e0b49d23c9197efd87f6c1b879aaea84b6` |
| `AndroidManifest.xml` | 190 | `65fd1af3404a6e8eece0e642eb3ab13c2ec45d30805dca7fc100790a3c28ad72` |
| `proguard.txt` | 34 | `eab49d637af9732e88519fcf468700f28db240bd3439b105055f427a3a6e6601` |

ملاحظات فحص:

- الـABIs الأربع كلها موجودة: `arm64-v8a`، `armeabi-v7a`، `x86_64`، `x86`.
- كل `.so` مبني بـNDK r27d على API 29 (`.note.android.ident`)،
  ومحاذاة LOAD ‏16KB (`0x4000`) — متوافق مع أجهزة 16KB page size.
- التبعيات الديناميكية فقط: `libc.so`، `libm.so`، `libdl.so`.
- `AndroidManifest.xml` داخل الـAAR: الحزمة `hev.socks5.tunnel` و
  `minSdkVersion=29` (انظر القيد أدناه).
- `proguard.txt` (قواعد consumer تُطبَّق تلقائياً مع الـAAR):
  `-keep class hev.htproxy.** { *; }`

## API الدقيق: `hev.htproxy.TProxyService`

الكلاس الوحيد في `classes.jar`، وهو `public final` بلا مُنشئ عام،
ويحمّل المكتبة عند أول استخدام (`System.loadLibrary("hev-socks5-tunnel")`).
التوقيعات مؤكدة بـ`javap` من الـAAR وبمصدر `android/hev/htproxy/TProxyService.java`
و`src/hev-jni.c` عند commit الـtag أعلاه:

```java
package hev.htproxy;

public final class TProxyService {
    public static native boolean TProxyStartService(String config_path, int fd);
    public static native boolean TProxyStopService();
    public static native boolean TProxyIsRunning();
    public static native long[]  TProxyGetStats();
}
```

لا توجد دوال `startService`/`stopService`/`getStats` بهذه الأسماء؛
الأسماء الفعلية هي `TProxy*` أعلاه. الدوال مسجّلة عبر `JNI_OnLoad` +
`RegisterNatives` على هذا الكلاس بالضبط، لذا **لا يجوز إعادة تسمية
الكلاس أو نقله لحزمة أخرى** (R8 محمي بقاعدة الـAAR) إلا ببناء native
مخصص بـ`PKGNAME`/`CLSNAME`.

### دلالات كل دالة (من `src/hev-jni.c`)

- `TProxyStartService(String config_path, int fd) : boolean`
  - `config_path`: مسار ملف إعداد YAML على نظام الملفات (ليس نصاً ولا
    asset؛ اكتبه في `filesDir` ومرّر مساره المطلق).
  - `fd`: ‏TUN fd من `VpnService.Builder.establish()` (عادة
    `parcelFileDescriptor.detachFd()`).
  - غير حاجبة: تُنشئ خيط عمل وتعيد فوراً. `true` تعني «بدأ الخيط»
    فقط، **لا** تعني أن الإعداد قُرئ أو النفق يعمل؛ فشل قراءة الإعداد
    ينهي الخيط بعدها. تحقق بعد مهلة قصيرة بـ`TProxyIsRunning()`/
    الإحصائيات وسجلّ `log-file` في الإعداد.
  - `false` إذا كانت الخدمة تعمل أصلاً، أو فشل تخصيص/إنشاء الخيط.
  - نسخة واحدة عالمية فقط؛ لا تشغيل متوازٍ ثانٍ.
  - ملكية `fd` تبقى للمتصل: hev يضبطه non-blocking (`FIONBIO`) ولا
    يغلقه عند الإيقاف (`src/hev-socks5-tunnel.c`: ‏«The fd belongs to
    the caller»). أغلق الـ`ParcelFileDescriptor` بنفسك **بعد** عودة
    `TProxyStopService()`.
- `TProxyStopService() : boolean`
  - حاجبة: تطلب الإيقاف وتنتظر `pthread_join` لخيط العمل؛ لا تستدعها
    من الخيط الرئيسي.
  - `true` عند نجاح الانتظار، وكذلك إذا لم يكن هناك خيط أصلاً
    (إيقاف مكرر آمن). `false` عند فشل الـjoin فقط.
- `TProxyIsRunning() : boolean`
  - علم ذرّي: يُضبط `1` قبل إنشاء الخيط ويُصفَّر عند خروج الخيط،
    لذا قد يعيد `true` لحظياً حتى لو سيفشل الإعداد فوراً.
- `TProxyGetStats() : long[4]`
  - الترتيب الدقيق: `[tx_packets, tx_bytes, rx_packets, rx_bytes]`.

### مثال إعداد YAML أدنى (يُكتب في filesDir وقت التشغيل)

```yaml
tunnel:
  mtu: 8500
  ipv4: 198.18.0.1
  ipv6: 'fc00::1'
  icmp: 'off'
socks5:
  address: 127.0.0.1
  port: 1080        # منفذ جسر SOCKS5 المحلي عندنا (عشوائي فعلياً)
  udp: 'tcp'        # 'tcp' = UDP-in-TCP، أو 'udp' = UDP-in-UDP؛ يقرره تصميم الجسر
misc:
  log-level: warn
  # log-file: /path/in/filesDir/hev.log
```

الحقول الكاملة في `conf/main.yml` بمصدر الإصدار (mapdns، timeouts،
`max-session-count`، إلخ). لا تضع `pid-file` على أندرويد (يحوّل
العملية إلى daemon).

## الدمج في Gradle (لم يُعدَّل بعد — خطوة للمالك)

في `app/build.gradle.kts` داخل `dependencies`:

```kotlin
implementation(files("libs/hev-socks5-tunnel-2.21.0.aar"))
```

هذا وحده يكفي: الـ`classes.jar` والـ`jni/<abi>/*.so` وقواعد R8
و`minSdk` تأتي من الـAAR. لا حاجة لـ`jniLibs` يدوي ولا لـNDK في
البناء. تقسيم ABI ‏(splits/App Bundle) قرار تغليف لاحق؛ الـAAR يضيف
نحو 360KB قبل الضغط لكل ABI.

## قيد minSdk — قرار مطلوب قبل الدمج

- التطبيق حالياً `minSdk = 24`، والـAAR يعلن `minSdkVersion = 29`
  والـ`.so` مبني فعلياً على API 29. الدمج كما هو سيُفشل manifest
  merger.
- الخيارات:
  1. **رفع `minSdk` إلى 29** (Android 10+): الأبسط والأأمن؛ يفقد
     Android 7–9 لكل التطبيق بما فيه WireGuard.
  2. إبقاء 24 مع `tools:overrideLibrary="hev.socks5.tunnel"` في
     manifest التطبيق **وتقييد وضع SSH/TLS برمجياً بـAPI ≥ 29**
     (لا تحميل لكلاس `TProxyService` أبداً تحت 29، لأن الـ`.so` قد
     يستخدم رموز API 29 فينهار التحميل). يبقى WireGuard عاملاً على
     24–28. يحتاج اختباراً على جهاز/محاكي API 24–28 للتأكد أن مجرد
     وجود الـ`.so` في APK لا يكسر شيئاً.
  3. بناء hev من المصدر بـNDK و`APP_PLATFORM` أخفض (مثلاً android-24)
     وإنتاج AAR خاص بنا — عمل إضافي وصيانة مستمرة مقابل كل تحديث.

لم يُتخذ القرار هنا؛ الدمج في Gradle متوقف عليه.

## الترخيص والإشعارات

- hev-socks5-tunnel: MIT، ‏Copyright (c) 2022 hev.
- مكوّنات مضمّنة ثابتاً في الـ`.so` عند commit الـtag:
  `hev-socks5-core` و`hev-task-system` و`yaml` (MIT، hev)، و`lwip`
  (BSD-3-Clause، Swedish Institute of Computer Science).
- النصوص الكاملة في `NOTICES` بجذر المشروع، ونسخة مطابقة في
  `app/src/main/assets/NOTICES.txt` لتُشحن داخل APK. أبقِ النسختين
  متطابقتين عند أي تحديث.

## تحديث الإصدار مستقبلاً

1. من صفحة إصدارات GitHub الرسمية، نزّل `hev-socks5-tunnel.aar`
   للإصدار الجديد واحصل على بصمة `digest` من GitHub API.
2. طابق SHA-256 قبل الاستبدال؛ سمِّ الملف
   `hev-socks5-tunnel-<version>.aar` وحدّث ملف `.sha256` بجانبه.
3. افحص محتوى الـAAR (ABIs، `javap` للكلاس، `minSdk`) — لا تفترض
   ثبات الـAPI بين الإصدارات.
4. حدّث هذا الملف (الإصدار، commit، البصمات) و`NOTICES` إن تغيّر
   شيء، ثم احذف الـAAR القديم من `app/libs/`.

---

# مكوّنات Native — libXray / Xray-core (وضع VMess/VLESS، من 1.2.0)

> آخر تحديث/تحقق: 2026-12-12. أي تحديث للإصدار يحدّث هذا القسم و`NOTICES` معاً.

## ما تم دمجه

| البند | القيمة |
|---|---|
| المكوّن | libXray (غلاف أندرويد حول Xray-core) |
| الإصدار | `v26.11.9` (Xray-core v26.11.9 مثبّتاً داخل الغلاف) |
| المصدر | https://github.com/XTLS/libXray/releases/tag/v26.11.9 |
| ملف الإصدار الأصلي | `libxray-android.zip` (~50.1MB) وبداخله `libxray-android/libXray.aar` |
| الملف عندنا | `app/libs/libXray-26.11.9.aar` (53,228,649 بايت) |
| الترخيص | الغلاف MIT (© 2023-2025 XTLS)، وXray-core ‏MPL-2.0 (انظر `NOTICES`؛ لم نعدّل أي ملف مصدر من النواة، والمصدر المقابل عند tag ‏v26.11.9 في المستودع الرسمي) |

## البصمات SHA-256 (تمت مطابقتها بعد التنزيل)

```text
1b1aa12124a7112af983a6cea74c77f27aadc6b650acf3c5a57019619ba9fa48  libxray-android.zip (المنشورة للإصدار)
4ddb0608ffee6e642ab9cda056c37df0b420a6b1e2be7292de33a1a3f3ca7a9a  libXray-26.11.9.aar
```

تحقق سريع: `cd app/libs && sha256sum -c libXray-26.11.9.aar.sha256`

محتوى الـAAR (تم فحصه بعد التنزيل):

- الـABIs الأربع: `arm64-v8a` ‏(34,318,704 بايت)، `armeabi-v7a` ‏(33,594,704)،
  `x86` ‏(33,598,504)، `x86_64` ‏(36,695,920) — كلها `libgojni.so` (نواة Go).
- `AndroidManifest.xml`: الحزمة `go.libXray.gojni` و`minSdkVersion=21`
  (وضع Xray عندنا مقيد عملياً بـ API 29+ بسبب hev، لا بسبب النواة).
- محاذاة LOAD ‏16KB (`0x4000`) في كل `.so` — متوافق مع أجهزة 16KB page size.
  بُني بـNDK r30 على API 21 (`.note.android.ident`).
- `proguard.txt` (consumer): `-keep class go.** { *; }` و`-keep class libXray.** { *; }`
  (مكررة أيضاً في `app/proguard-rules.pro`؛ التصغير مغلق حالياً).

## API وحماية السوكيتات (protect) — مؤكد بـ javap من الـAAR

```java
package libXray;
public abstract class LibXray {
    public static final long LibXrayAPIVersion = 3L;
    public static native String invoke(String requestJSON);
    public static native void registerDialerController(DialerController c);
    public static native void registerListenerController(DialerController c);
    public static native void registerProcessFinder(ProcessFinder f, long sdk);
    public static native void setDNS(DialerController c, String server) throws Exception;
    public static native void resetDNS();
}
public interface DialerController { boolean protectFd(long fd); }
```

- **تسجيل DialerController موجود**، لذا اخترنا libXray ولم نحتج البديل
  AndroidLibXrayLite ولا حيلة `addDisallowedApplication`. في `HeroVpnService`
  نوصّل `protectFd` بـ `VpnService.protect(fd)` قبل `runXray`، ونستدعي
  `setDNS(controller, "<dns>:53")` ثم `resetDNS()` بعد `stopXray`.
- `invoke` يأخذ JSON: ‏`{"apiVersion":3,"method":"runXray","payload":{"xrayJson":"…"}}`
  ويعيد `{"success":true,"data":{},"error":""}`. نستخدم: `testXray`،
  `runXray`، `stopXray`، `getXrayState`، `xrayVersion`. أخطاء النواة الخام
  لا تُعرض ولا تُسجَّل (قد تتضمن أجزاء إعداد)؛ رسائل عربية مرحلية فقط.
- تشغيل النواة: SOCKS inbound على `127.0.0.1` بمنفذ محجوز مسبقاً و`udp:true`،
  ثم فحص SOCKS5 CONNECT إلى 1.1.1.1:443 (مهلة ~8 ثوانٍ)، ثم TUN/hev.
  لا «متصل» قبل نجاح الخطوات كلها.

## خطر Go runtime مزدوج (غير مختبر على جهاز)

مكتبة WireGuard الحالية (`com.wireguard.android:tunnel`) لا تحتوي `go.Seq`
لكن فيها `libwg-go.so`، وlibXray يحمل Go runtime خاصاً به (`libgojni.so` +
`go.Seq`). تحذير libXray الرسمي: لا تحمّل Go runtime ثانياً مستقل البناء في
نفس العملية. نظرياً قد ينهار التحميل/التشغيل عند استخدام الوضعين في نفس
عملية التطبيق. لم نعيد هيكلة العمليات في 1.2.0؛ هذا **غير مختبر على جهاز
حقيقي** ويجب اختباره على هاتف أحمد: اتصال WireGuard ثم فصل ثم VMess/VLESS
(والعكس) في نفس جلسة التطبيق دون إغلاقه. إن ظهر انهيار، الحل نقل أحد
الوضعين لعملية منفصلة (`android:process`) أو دمج النواة في بناء Go واحد.

## تحديث الإصدار مستقبلاً

1. من إصدارات libXray الرسمية نزّل `libxray-android.zip` وطابق SHA-256 المنشور.
2. افحص الـAAR (ABIs، `minSdk`، محاذاة 16KB، `javap` لواجهة `LibXray`/
   `DialerController`) — لا تفترض ثبات الـAPI (الغلاف لا يضمن استقرارها).
3. سمِّ الملف `libXray-<version>.aar` وحدّث `.sha256` وهذا القسم و`NOTICES`.

## اختبار loopback لنواة Xray (2026-12-12)

نُزّل `Xray-linux-64.zip` من إصدار XTLS/Xray-core الرسمي v26.11.9 وطُوبق
SHA-256 مع ملف `.dgst` المنشور
(`b651f7e1d9966ee2c1b1ee1bf8b52c72771824d3065dce96bbc8bcc19ed95f82`).
شُغّل سيرفر محلي (VMess على 127.0.0.1:10001 وVLESS على 127.0.0.1:10002،
UUID اصطناعي) وعميلان بسوكس محلي (11080/11081) وخادم HTTP محلي، ونجح
`curl --noproxy '*' --socks5-hostname` عبر العميلين في جلب الصفحة المحلية
(VMess وVLESS). هذا يثبت توافق إعدادات النواة/البروتوكولين محلياً، ولا
يثبت عمل الـAAR على أندرويد أو أي سيرفر خارجي.

---

# تقييم Hysteria2 / TUIC / OpenVPN (1.7.0، 2026-12-12)

## Hysteria2 — منفّذ بنواة Xray الحالية
Xray-core 26.11.9 يدعم Hysteria2 أصلاً (outbound `protocol:"hysteria"`،
`settings:{version:2,address,port}`، و`streamSettings.method:"hysteria"` مع
`hysteriaSettings:{version:2,auth}`)، بما فيه salamander عبر
`finalmask.udp[{type:"salamander"}]`، وقفز المنافذ عبر
`finalmask.quicParams.udpHop`، وتثبيت الشهادة عبر
`tlsSettings.pinnedPeerCertSha256`. لا مكوّن جديد ولا زيادة حجم ولا ترخيص جديد
(Xray-core ‏MPL-2.0 كما هو موثق أعلاه). تحقق loopback محلي بثنائي
Xray-linux-64 الرسمي v26.11.9 (بصمته مطابقة للموثقة أعلاه): سيرفر وعميل
Hysteria2 محليان بشهادة ذاتية مثبّتة البصمة، ونجح جلب صفحة HTTP محلية عبر
SOCKS العميل. لم يُختبر على هاتف/سيرفر خارجي بعد.

## TUIC — غير منفّذ في 1.7.0 (قيد نواة/ترخيص/حجم)
Xray-core لا ينفّذ TUIC إطلاقاً. البدائل الجاهزة مرفوضة ترخيصياً لتطبيق
مغلق: sing-box/sing-quic ‏GPL-3.0-or-later مع شرط الاسم (سبق رفضه)،
وdaeuniverse/outbound ‏AGPL-3.0، وعميل TUIC الرسمي القديم GPL-3.0،
وmihomo ‏GPL-3.0. الطريق المقبول ترخيصياً هو **shoes** ‏(MIT، Rust) عبر JNI
داخل العملية مع callback ‏`protect(fd)` موثّق لأندرويد، لكن لا AAR جاهزاً:
يلزم تثبيت Rust/cargo-ndk وبناء `libshoes.so` لكل ABI وكتابة الغراء،
والحجم التقديري 12–25MB لكل ABI (المشروع متعدد البروتوكولات بلا feature
flags)، مع تدقيق تبعياته (منها مكوّنات MPL-2.0). هذا عمل نواة مستقل لم
يُنجز في 1.7.0؛ روابط `tuic://` تُرفض برسالة عربية صريحة بدل ادعاء دعم.
القرار البديل للمالك: قبول GPL على التطبيق كله مقابل sing-box، أو تمويل
بناء shoes وقصّه.

## OpenVPN — غير منفّذ في 1.7.0 (قيد بناء/ترخيص)
الطريق النظيف الوحيد الناضج: **OpenVPN3 باختيار MPL-2.0** من ترخيصه
المزدوج (AGPL-3.0 أو MPL-2.0) مع بناء NDK وغراء JNI/SWIG من كتابتنا
وTunBuilder فوق `VpnService.Builder`، دون LZO ‏(GPL)، وحجم تقديري
2.5–4.5MB لـarm64. مرفوض: ics-openvpn ‏GPLv2 (صاحبه يشترط ترخيصاً مدفوعاً
للتطبيقات المغلقة)، ومكتبات Maven مثل io.github.tim06 التي تدّعي Apache-2.0
فوق سلالة GPL/AGPL بمصدر غير قابل للتدقيق (رابط مصدرها 404 وقت الفحص) —
لا يمكن إعادة ترخيص كود upstream إلى Apache. بناء OpenVPN3 من المصدر
(تبعيات OpenSSL/mbedTLS وAsio وLZ4 وjsoncpp) عمل نواة مستقل لم يُنجز في
1.7.0؛ ملفات `.ovpn` تُكشف عند الاستيراد برسالة عربية صريحة. MPL-2.0
copyleft ضعيفة على مستوى الملف: بقية التطبيق تبقى مغلقة، مع إتاحة مصدر
ملفات OpenVPN3 وتعديلاتها وإبقاء الإشعارات عند التنفيذ مستقبلاً.

---

# TUIC — منفّذ في 1.8.0 بنواة sing-quic (2026-12-12)

قرار النشر العام GPL-3.0 (حساب herokarate) أزال قيد الترخيص في 1.7.0.

| البند | القيمة |
|---|---|
| المكوّن | libherotuic.so — غلافنا (cgo c-shared + JNI يدوي، بلا gomobile/go.Seq حتى لا يصطدم بـ libXray) حول عميل TUIC v5 من sing-quic، يقدّم SOCKS5 محلياً (TCP CONNECT + UDP ASSOCIATE) يستهلكه hev كما في وضع Xray |
| sing-quic | v0.7.1، commit `8601a428f4db7fc011b3656080bf4c428ca62417`، GPL-3.0-or-later |
| sing | v0.9.0-beta.4، commit `3f8f790b7a2968307bbf900544fc8030791c715e`، GPL-3.0-or-later |
| تبعيات غير مباشرة | مثبّتة في `native/tuic/go.mod` و`go.sum` (sagernet/quic-go، metacubex/utls، golang.org/x/*) |
| البناء | Go 1.27.5 + Android NDK r27c (27.2.12479018)، API 24 لكل ABIs، `-buildmode=c-shared -trimpath -ldflags "-s -w -buildid="` ثم llvm-strip؛ محاذاة LOAD ‏16KB في 64-bit |
| المصدر المقابل | `native/tuic/` في المشروع (core/cabi/include/jni/scripts/go.mod/go.sum/REPORT.md) |
| الملفات | `app/src/main/jniLibs/<abi>/libherotuic.so` |

شرط الاسم في ترخيص sing-box لا ينطبق (لا كود sing-box مرتبط؛ استُخدم
ثنائيه للاختبار فقط) ونلتزم به عملياً: الاسم Hero TUIC لا sing-box.

## البصمات SHA-256 والأحجام

```text
2512cc0189623fb0ebf0ca3ff3bf3aa979c551fc70c2bcb80c808d6297991ab5  arm64-v8a/libherotuic.so (9,714,192 بايت)
4a53ff90b03364fd24d70761a11f3b70fad0f37586368d23936e740a643b5c30  armeabi-v7a/libherotuic.so (9,821,592 بايت)
817600265883ff1da385f53c2ce667466cba3d467934349724aa1fd0592a0e8f  x86/libherotuic.so (9,846,636 بايت)
c09275fbca184b8c0ddc111b6dfe13546bbb6d1de9f18786e4e69fff4c357ec9  x86_64/libherotuic.so (10,513,456 بايت)
```

تنزيلات البناء: android-ndk-r27c-linux.zip ‏SHA1
`090e8083a715fdb1a3e402d0763c388abb03fb4e` (جدول إصدار NDK الرسمي)،
وSHA256 ‏`59c2f6dc96743b5daf5d1626684640b20a6bd2b1d85b13156b90333741bad5cc`.

## الواجهة والدمج

- Kotlin: `com.auravpn.app.tuic.TuicNative.start(configJson, protectCallback): String?`
  ‏(null = نجاح) و`stop()` و`statusJson()` و`version()`.
- `protect(fd)` يُستدعى من خيوط native قبل connect() لكل سوكيت UDP
  خارجي ويوصَّل بـ `VpnService.protect(fd)`.
- إعداد JSON: host/port/uuid/password/sni/disableSNI/alpn/
  allowInsecure/congestion ‏(cubic|bbr|new_reno)/udpRelayMode
  ‏(native|quic)/socksPort/resolvedIP/probe. ‏`resolvedIP` يُحلّ في
  Kotlin قبل قيام TUN حتى لا يفتح Go سوكيت DNS غير محمي.
- الدمج في `HeroVpnService.connectTuic`: بدء النواة بفحص QUIC ←
  فحص SOCKS5 CONNECT ← TUN/hev ← «متصل»، وعدادات من hev.
- بروفايلات TUIC تعيش في مخزن Xray المشفر نفسه (روابط tuic://
  لصقاً وملفاً وQR ومن الاشتراكات) وSmart Connect يضمّنها دون
  قياس TCP (QUIC/UDP).

## اختبار loopback (2026-12-12)

سيرفر TUIC محلي من sing-quic نفسه + عميلنا على Linux عبر SOCKS:
نجح TCP (جلب صفحة محلية باسم نطاق) وUDP ASSOCIATE ‏(echo) و
disableSNI. ثنائي sing-box الرسمي 1.14.9 نُزّل وطُوبقت بصمته
وتحقق إعداده، لكنه لا يكمل handshake داخل VM البناء (جدارها يرفض
UDP بـ sendto لوجهة صريحة)؛ اختبار التوافق معه أو مع سيرفر عام
يبقى لجهاز حقيقي. TUIC بلا إقرار مصادقة: كلمة مرور خاطئة قد تظهر
عند أول ترافيك فقط، وفحص SOCKS بعد البدء يغطي ذلك عملياً.
لم يُختبر على هاتف/سيرفر خارجي بعد.

---

# OpenVPN — منفّذ في 1.8.0 بثنائي منفصل (2026-12-12)

قرار النشر العام GPL-3.0 أزال قيد 1.7.0، لكن OpenVPN نفسه GPL-2.0:
لذلك يُشحَن ك**برنامج منفصل** (عملية مستقلة بواجهة management العامة،
mere aggregation) لا كمكتبة مرتبطة داخل عملية التطبيق.

| البند | القيمة |
|---|---|
| المكوّن | libheroopenvpn.so — ثنائي OpenVPN 2.x ‏PIE بربط static كامل (OpenVPN + OpenSSL + LZO + LZ4) يُشغَّل من nativeLibraryDir، وغراء Kotlin من كتابتنا (`OpenVpnEngine`) يتحكم به عبر management interface على Unix socket |
| الأساس | ics-openvpn v0.7.69 (`f669267e`) لقائمة المصادر وملفات البناء/config.h فقط؛ لم يُنسخ أي كود Java منه |
| OpenVPN | 2.8_git (`c29ee42e`، يطبع 2.7-icsopenvpn)، GPL-2.0 مع استثناء ربط OpenSSL |
| OpenSSL | 4.1.0-dev (`b280e0c0`)، Apache-2.0 |
| LZ4 / LZO | 1.9.4 (`5ff83968`) BSD-2 / 2.10 GPL-2.0 |
| البناء | NDK r27c، API 24، Release stripped؛ `packaging.jniLibs.useLegacyPackaging=true` إلزامي لاستخراج الثنائي عند التثبيت |
| المصدر المقابل | `native/openvpn/` (CMake + hero_main.c + fetch.sh المثبّت بالبصمات + build-abi.sh + REPORT.md) |
| الملفات | `app/src/main/jniLibs/<abi>/libheroopenvpn.so` |

تنزيلات مثبّتة SHA-256: ics-openvpn v0.7.69 ‏`10344ab9…ea2`،
OpenVPN ‏`2df6e1bc…5a6f`، OpenSSL ‏`39a066e8…ad7c`، LZ4 ‏`11b926f9…9e`
(الكاملة في `native/openvpn/fetch.sh` ويتحقق منها عند إعادة البناء).

## البصمات SHA-256 والأحجام

```text
c3e4689fbcb73857d9d7fda6569057de86d72d6662b84e707850533daab2cb73  arm64-v8a/libheroopenvpn.so (5,612,352 بايت)
2c98289b56bc50f618a14341bcae35ce7ef9f252fa509f616fcd2d1ff81b06a7  armeabi-v7a/libheroopenvpn.so (3,571,928 بايت)
1e51167a6953b14c881d23f489cefa9de19ec5551e24d6167c4146cfd26cdef4  x86/libheroopenvpn.so (5,969,540 بايت)
288141b591be5b76f87ecfb858d94f706ed108d82e428ba647e1a03c27bc2007  x86_64/libheroopenvpn.so (6,561,392 بايت)
```

## السلوك والدمج

- config يُنقّى قبل التشغيل (رفض تنفيذي/إداري وشهادات خارجية وTAP)
  ويُمرَّر عبر stdin فقط؛ الاعتماد عبر management-query-passwords؛
  لا أسرار في argv أو على القرص أو في السجل (يُنقّى).
- protect() عبر PROTECTFD/SCM_RIGHTS، وبناء TUN من طلبات NEED-OK
  ‏(عناوين/DNS/مسارات مدفوعة) مع Split Tunneling وDNS/MTU التطبيق،
  ومسارات مستثناة بـ excludeRoute ‏(13+) أو طرح CIDR فعلياً، وحجب
  عائلة العنوان الغائبة منعاً للتسريب.
- مراحل من STATE وعدادات BYTECOUNT؛ لا «متصل» إلا بعد STATE
  CONNECTED وقيام TUN. مهلة connect ‏75 ثانية.
- UDP وTCP وtls-auth/tls-crypt inline وauth-user-pass مدعومة.

## اختبار loopback (2026-12-12)

سيرفر وعميل OpenVPN حقيقيان من نفس المصادر محلياً: نجح TCP +
tls-crypt + auth-user-pass + شهادات inline حتى CONNECTED مع
PROTECTFD وIFCONFIG/ROUTE/DNS وOPENTUN وBYTECOUNT، ومرّت قناة
بيانات ICMP عبر النفق المشفر AES-256-GCM ذهاباً وعودة، وفشلت
كلمة المرور الخاطئة فوراً، ونجح tls-auth وcompress lz4-v2.
UDP لم يُختبر (حاوية البناء ترفض UDP loopback) ولا هاتف فعلي بعد؛
أول اختبار على الهاتف يجب أن يكون ملف UDP حقيقياً.

---
