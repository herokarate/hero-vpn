# Hero VPN — نواة OpenVPN: تقرير التسليم

## الخلاصة

تم بناء عميل OpenVPN فعلي كامل لأربع ABIs وغراء Kotlin بالواجهة المطلوبة
تماماً (`OpenVpnEngine` في `com.auravpn.app.openvpn`)، واختُبر البروتوكول
وقناة البيانات فعلياً في loopback محلي (TCP؛ UDP محجوب في هذه الحاوية).
لم يُعدَّل `vpn-app` إطلاقاً؛ كل شيء في `openvpn-core2/` و`artifacts/`
جاهز للنسخ.

## الاختيار: الطريق (أ) ics-openvpn — بثنائي واحد وغراء خاص بنا

- **لماذا ليس OpenVPN3؟** يحتاج SWIG/Asio/fmt/jsoncpp وغراء TunBuilder
  كبيراً من الصفر؛ الطريق (أ) يعطي محركاً مجرّباً على أندرويد منذ عقد
  وبروتوكول management موثّقاً في المصدر نفسه.
- **المعمارية:** عملية OpenVPN 2.x منفصلة (`libheroopenvpn.so` في
  jniLibs، ثنائي PIE بربط static كامل) تُشغَّل من `nativeLibraryDir`،
  وغراء Kotlin مكتوب هنا من الصفر يتحكم بها عبر management interface
  على Unix socket في cacheDir. لم ننسخ أي كود Java من ics-openvpn؛
  قرأنا البروتوكول من مصدره ومن `manage.c`/`route.c`/`tun.c`.
- **فرق عن upstream:** ics يبني `libopenvpn.so` + `libovpnexec.so`
  فارغاً يعتمد عليه؛ نحن نربط كل شيء static في PIE واحد
  (`glue/native/CMakeLists.txt`) ونتخطى OpenVPN3/SWIG/fmt/mbedTLS
  نهائياً. قائمة مصادر OpenVPN (102 ملف) منسوخة حرفياً من CMakeLists
  الخاص بـ ics v0.7.69، و`config.h` (`TARGET_ANDROID`،
  `ENABLE_MANAGEMENT`) وملفات `openssl.cmake`/`lzo.cmake`/`lz4.cmake`
  من نفس الشجرة المثبّتة.

## المصادر المثبّتة (curl tarballs فقط، بمهلات وبصمات)

| المكوّن | الإصدار | المصدر | SHA-256 للتنزيل |
|---|---|---|---|
| ics-openvpn | v0.7.69 (`f669267e`) | codeload.github.com/schwabe/ics-openvpn | `10344ab9…ea2` |
| OpenVPN | 2.8_git، يطبع `2.7-icsopenvpn` (`c29ee42e`) | schwabe/openvpn (submodule) | `2df6e1bc…5a6f` |
| OpenSSL | 4.1.0-dev (`b280e0c0`) | schwabe/platform_external_openssl | `39a066e8…ad7c` |
| LZ4 | 1.9.4 (`5ff83968`) | lz4/lz4 | `11b926f9…9e` |
| LZO | 2.10 | vendored داخل ics-openvpn | (ضمن tarball ics) |

البصمات الكاملة وروابط التنزيل في `scripts/fetch.sh` (يتحقق بـ
`sha256sum -c`، وكل curl بـ `--max-time 170` داخل `timeout 180`).

## التراخيص

- الثنائي: OpenVPN **GPL-2.0** (مع استثناء ربط OpenSSL/Apache-2.0) +
  LZO GPL-2.0 + OpenSSL Apache-2.0 + LZ4 BSD-2. نصوصها في
  `artifacts/licenses/`.
- غراء Kotlin وCMake الخاص بنا: GPL-3.0 كالتطبيق.
- **تنبيه دمج:** GPL-2.0-only وGPL-3.0 لا يندمجان في عمل واحد؛
  الأساس هنا أن الثنائي **برنامج منفصل** (عملية مستقلة، واجهة
  management العامة) يُوزَّع بجانب التطبيق (mere aggregation).
  حافظ على ذلك: لا ربط JNI داخل العملية، وانشر مصدر الثنائي
  (fetch/build scripts + الإصدارات المثبّتة) في مستودع GitHub مع
  نصوص التراخيص وNOTICES. هذا ليس استشارة قانونية.
- ics-openvpn له شرط إضافي حول استخدام أجزائه؛ لم نستخدم كوده
  Java، لكن ملفات البناء/`config.h` من شجرته — أبقِ إسناده في
  NOTICES (`artifacts/licenses/ics-openvpn-LICENSE.txt`).

## البناء والحجم (NDK r27c، API 24، Release، stripped)

| ABI | الحجم | gzip-9 (≈ زيادة APK) | SHA-256 |
|---|---|---|---|
| arm64-v8a | 5,612,352 | 2,247,994 | `c3e4689f…b73` |
| armeabi-v7a | 3,571,928 | 1,985,571 | `2c98289b…7a` |
| x86_64 | 6,561,392 | 2,421,083 | `288141b5…007` |
| x86 | 5,969,540 | 2,439,329 | `1e51167a…4` |

كلها PIE (`Type: DYN`) ولا تعتمد إلا على `libc/libm/libdl` من النظام.
APK arm64 فقط يزيد ~2.25MB مضغوطاً؛ universal بأربع ABIs ~9.1MB.

إعادة البناء:
```bash
cd openvpn-core2
./scripts/fetch.sh                 # تنزيل + تحقق بصمات + symlinks
./scripts/build-abi.sh arm64-v8a   # أو armeabi-v7a / x86_64 / x86
# NDK يُفترض في ../android-ndk-r27c أو مرّر NDK=/path
```

## واجهة الدمج (كما طُلبت، دون أي تعديل)

```kotlin
class OpenVpnEngine(
    service: VpnService, profile: OpenVpnProfile,
    dnsOverride: List<String>, mtuOverride: Int?,
    splitTunnel: SplitTunnelConfig,
    onPhase: (OpenVpnPhase) -> Unit, log: (String) -> Unit,
    onStats: (rx: Long, tx: Long) -> Unit
) { fun connect(); fun disconnect() }
```
تطابق استدعاء `HeroVpnService.connectOpenVpn` الحالي حرفياً.
`OpenVpnPhase` الموجود في التطبيق يُستخدم كما هو (لم نعرّفه مجدداً).
ملفات الدمج في `artifacts/`:
- `jniLibs/<abi>/libheroopenvpn.so` ← `app/src/main/jniLibs/`
- `kotlin/com/auravpn/app/openvpn/{OpenVpnEngine,OpenVpnConfigSanitizer,CidrRoutes}.kt`
  ← نفس المسار في التطبيق
- `licenses/` ← NOTICES/أصول التراخيص
- `native/` ← مصدر إعادة البناء (CMake + scripts)

### ⚠️ شرط دمج إلزامي واحد
التطبيق حالياً لا يستخرج jniLibs، والتنفيذ من داخل APK مستحيل،
وأندرويد 10+ يمنع التنفيذ من مجلد البيانات. أضف في
`app/build.gradle.kts`:
```kotlin
packaging { jniLibs { useLegacyPackaging = true } }
```
(أو `android:extractNativeLibs="true"` في المانيفست). بدونه يرمي
المحرك رسالة عربية واضحة بدل الفشل الصامت. يؤثر على كل jniLibs
(استخراج عند التثبيت) لكنه سلوك ics-openvpn نفسه.

## سلوك المحرك

- **config:** يُنقّى (`OpenVpnConfigSanitizer`): رفض التوجيهات
  التنفيذية/الإدارية والشهادات الخارجية وTAP برسائل عربية بلا قيم
  من الملف؛ حذف ما يملكه المحرك (management/dev/verb/daemon/log…)؛
  `auth-user-pass <file>` تصبح مجردة. ثم ترويسة management + ذيل
  يفرض `dev tun, persist-tun/key, auth-nocache, auth-retry none,
  resolv-retry 15, connect-retry 2 20` و`client` عند غيابه و
  `auth-user-pass` إن وُجد اسم مستخدم و`tun-mtu` عند override.
  يُمرَّر عبر **stdin** فقط — لا أسرار في argv ولا على القرص.
- **اعتماد:** `management-query-passwords`؛ Auth من البروفايل،
  Private Key يجرب كلمة مرور البروفايل. فشل المصادقة يفشل فوراً
  (`auth-retry none` + رسالة عربية) بدل حلقة إعادة سؤال.
- **protect():** عند `PROTECTFD` يصل fd عبر SCM_RIGHTS؛ نستخدم
  `ParcelFileDescriptor.dup()` للحصول على رقم fd عام لنفس السوكيت
  دون reflection على `getInt$` المخفية، ثم `service.protect()`.
- **TUN:** طلبات NEED-OK ‏(IFCONFIG/IFCONFIG6/ROUTE/ROUTE6/
  DNSSERVER/DNS6SERVER/DNSDOMAIN/HTTPPROXY) تُراكم، وعند OPENTUN
  يُبنى `VpnService.Builder` (عناوين، MTU، DNS، بحث، مسارات،
  HTTP proxy على Q+، metered=false) ويُرسَل TUN fd عبر SCM_RIGHTS
  وتُغلق نسختنا (موت العملية يزيل النفق). `PERSIST_TUN_ACTION`
  يقارن بصمة الإعداد: NOACTION عند التطابق وإلا OPEN_BEFORE_CLOSE.
- **مسارات:** المستثناة تُعرف ببوابة أندرويد الوهمية
  `127.100.103.119`/`android-gw`؛ أندرويد 13+ يستخدم
  `excludeRoute`، والأقدم يطرح CIDR فعلياً (`CidrRoutes.subtract`،
  IPv4+IPv6). عائلة عنوان غائبة تبقى محجوبة (لا تسريب IPv6)،
  عكس افتراضي ics.
- **DNS:** أولوية `dnsOverride` (إعداد التطبيق) ثم المدفوع من
  السيرفر ثم `profile.dns`. **MTU:** `mtuOverride` يُحقن tun-mtu
  ويُستخدم في Builder، وإلا المدفوع.
- **Split tunneling:** `allowed()/disallowed()` من
  `SplitTunnelConfig` كما في بقية الأوضاع؛ وضع ONLY بلا أي تطبيق
  موجود لا يفتح النفق للكل بصمت (يقيّد بتطبيقنا + تحذير بالسجل).
- **مراحل/عدادات/سجل:** STATE→المراحل، BYTECOUNT كل ثانيتين
  (rx=in, tx=out)، LOG بعد حذف أسطر `MANAGEMENT: CMD` واستبدال
  اسم المستخدم/كلمة المرور بـ `***`. أخطاء TLS/شهادة/DNS/رفض
  تُترجم لرسائل عربية.
- **connect()** حاجبة بمهلة 75 ثانية حتى STATE CONNECTED فعلاً؛
  بعدها خيط الإدارة يستمر (عدادات، RECONNECTING→CONNECTING، موت
  العملية→ERROR). **disconnect()** غير حاجبة، idempotent، ترسل
  SIGINT ثم destroy تدريجياً، ولا تستدعي onPhase (الخدمة تدير
  الواجهة عند الفصل — تجنّباً لمسح حالة ERROR بعد fail()).

## ما اختُبر فعلياً

1. **بناء أندرويد:** الأربع ABIs نجحت (arm64 ~2م41ث)، ELF/PIE
   وNEEDED فُحصت بـ llvm-readelf.
2. **منطق نقي JVM:** 31/31 فحصاً (`tests/PureLogicTest.kt`):
   تنقية/رفض/تهريب + طرح CIDR ‏(def1−سيرفر، /16 من /8، IPv6).
3. **تجميع المحرك** ضد `android-35/android.jar` مع stubs مطابقة
   لتوقيعات التطبيق: ناجح بلا تحذيرات.
4. **Loopback بروتوكولي كامل** (`tests/loopback/harness.py`):
   سيرفر وعميل OpenVPN حقيقيان من نفس المصادر — العميل ببناء
   `TARGET_ANDROID` نفسه (نسخة Linux x86_64 منه)، والسيرفر بنفس
   المصادر مع `TARGET_LINUX` لأن وضع السيرفر غير مدعوم في بناء
   أندرويد. الحزام يحاكي المحرك: management-client/hold، كلمة
   مرور عبر management، NEED-OK كلها، TUN fd عبر SCM_RIGHTS
   (socketpair بدل TUN نواة — لا CAP_NET_ADMIN في الحاوية).
   النتائج، كلها PASS:
   - TCP + tls-crypt + auth-user-pass + شهادات inline: CONNECTED،
     PROTECTFD بfd فعلي، IFCONFIG ‏10.8.0.2/24، IFCONFIG6،
     مسار افتراضي عبر 10.8.0.1، مسار مستثنى عبر البوابة الوهمية،
     ROUTE6 ::/0، DNS/DNS6/DOMAIN، OPENTUN، BYTECOUNT متدفق.
   - **قناة بيانات:** ICMP echo حُقن في TUN العميل، وصل حرفياً
     لطرف TUN السيرفر (tun_afunix) عبر النفق المشفر AES-256-GCM،
     والرد عاد لـ TUN العميل.
   - كلمة مرور خاطئة: Verification Failed + خروج العميل
     (auth-retry none) + لا CONNECTED أبداً.
   - tls-auth (key-direction) وcompress lz4-v2: نفس النجاح الكامل.

## قيود صريحة / غير مختبر

- **UDP غير مختبر في loopback:** الحاوية ترفض UDP loopback بـ
  EPERM (حتى Python خام)، وTCP loopback يعمل. كود UDP هو نفسه
  كود ics/OpenVPN upstream ولم نغيّره، لكن لا ادعاء اختبار هنا.
  أول اختبار هاتف يجب أن يكون ملف UDP حقيقياً.
- **لا اختبار على هاتف فعلي:** `VpnService.Builder.establish()`،
  `protect()` الحقيقي، استخراج jniLibs، وسلوك الشبكات الحقيقية
  غير مختبرة هنا — تحتاج بناء التطبيق بعد الدمج وتجربة أحمد.
- **OpenSSL 4.1.0-dev وOpenVPN 2.8_git** إصدارات تطويرية من
  شجرة ics v0.7.69 الإنتاجية؛ `ENABLE_DEBUG` مفعّل في config.h
  الخاص بهم كما يشحنون. إن أردت محافظة أكثر، ثبّت ics أقدم
  (OpenVPN 2.6 + OpenSSL 3.x) بنفس السكربتات بتغيير الإصدارات.
- لا دعم: TAP، شهادات خارجية/pkcs11/مفاتيح خارجية، SSO/webauth،
  static-key p2p غير مختبر (يمرّر config لكن بلا client)،
  كلمة مرور مفتاح خاص منفصلة عن كلمة مرور الحساب.
- إعادة اتصال داخلية (ping-restart) تعيد استخدام TUN عند تطابق
  الإعداد؛ تغيير الشبكة (Wi-Fi↔بيانات) يعتمد على إعادة اتصال
  الخدمة/المحرك كاملاً، لا `network-change` management.
- مهلة connect 75 ثانية ثابتة؛ شبكات بطيئة جداً قد تحتاج رفعها.

## بنية المجلد

```
openvpn-core2/
  REPORT.md            هذا التقرير
  artifacts/           جاهز للنسخ إلى vpn-app (jniLibs/kotlin/licenses/native)
  glue/kotlin/         مصدر الغراء (نفس artifacts/kotlin)
  glue/native/         CMakeLists.txt + hero_main.c + symlinks للمصادر
  scripts/             fetch.sh (مثبّت+بصمات) وbuild-abi.sh
  tests/               PureLogicTest.kt + stubs + loopback/ (harness+tunpeer+pki script)
  src/ics-openvpn/     الشجرة المثبّتة مع submodules (لا تُحرَّر)
  downloads/ build/    tarballs ومخرجات بناء (قابلة للحذف/إعادة الإنتاج)
```
