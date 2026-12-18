# Hero VPN

**[English](#english) | [العربية](#العربية)**

[![Build APK](https://github.com/herokarate/hero-vpn/actions/workflows/build-apk.yml/badge.svg)](https://github.com/herokarate/hero-vpn/actions/workflows/build-apk.yml)
[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)

---

## English

Hero VPN is a free, open-source Android VPN app (Kotlin + Jetpack
Compose, Material 3) that speaks many protocols in one app, with honest
connection states: it never says "connected" before the real
handshake/authentication succeeds, and its counters come from the
actual tunnel. **1.15.0 is the first published release.**

### Protocols

One mode is active at a time:

- **TLS/SSH** (Android 10+) — SSH tunnel optionally wrapped in TLS with
  SNI and payload support (direct / payload / SNI-host methods), UDP via
  udpgw. The sanitized log names the SNI host actually used.
- **Xray** (Android 10+) — VMess, VLESS, Trojan, Shadowsocks and
  Hysteria2 links with TLS, REALITY, WebSocket, gRPC, XHTTP and KCP.
- **TUIC** — `tuic://` links (paste, file, QR, subscriptions).
- **OpenVPN** — `.ovpn` files with inline certificates, UDP/TCP,
  tls-auth/tls-crypt, optional username/password and 2FA challenges.
- **DNS only** — not a VPN: only DNS queries go to a server you pick
  (AdGuard ad-blocking, Google, Cloudflare, Quad9 or custom IPv4).
  Your IP and country do not change in this mode.

Encrypted TLS Tunnel files (`.tls`/`.tnl`) are proprietary and cannot be
imported directly; copy their visible settings manually into a TLS/SSH
profile if they are not locked.

### Features

- **Free servers**: OpenVPN from the volunteer
  [VPN Gate](https://www.vpngate.net/) network (with a backup mirror
  if the official list is unreachable), a separate VPNBook tab with
  manual-import guidance (the app never fetches its rotating password),
  and V2Ray (Shadowsocks/VMess/VLESS) merged from two public lists with
  source labels. A real OpenVPN response probe marks silent servers,
  the fastest replying sort first, a one-tap button connects to the
  fastest TCP 443 responder, and tapping a server starts a diversified
  automatic move-on chain (at most 5 attempts). Chain attempts are
  temporary and never saved to My profiles; only a free server that
  actually connects is saved, once. The VPN Gate list merges the
  official API and a public mirror of the same data (both rotate
  partial subsets), refreshes when older than 30 minutes, and probe
  results expire per entry and per network type so dead responders
  do not stay on top. Free servers are run by
  unknown third parties: use them for trials only, never for banking or
  sensitive accounts.
- **Smart Connect** measures your profiles across modes, connects to
  the fastest, and fails over automatically. HTTPS subscriptions with
  deduplication, split tunneling, QR scan/import/share, per-profile
  export with credential warnings, and password-encrypted backup.
- **Every profile is editable in-app** with validation, keeping its id,
  favourite and metadata. Delete asks for confirmation, then shows a
  small 8-second Undo row in the deleted profile's own place in the
  list, restoring the profile and its associations. A unified
  sounds-and-vibration system (Settings → Sounds and vibration, on by
  default at moderate strength) confirms real transitions only:
  connect/disconnect tones and vibration, a familiar delete sound
  with a soft restore sound, computer-sharing start/stop feedback,
  light touch pulses and a final-failure alert, each group switchable
  with a global vibration-strength control. Sounds respect the
  phone silent/vibrate mode.
- **Computer sharing**: a manually enabled LAN SOCKS5+HTTP proxy so a
  computer on the same network can use the phone's tunnel, with
  per-session credentials, a top-bar shortcut and its own Settings
  section. It stops immediately if the tunnel drops, can optionally
  resume with the same credentials when the tunnel returns, and never
  runs without a tunnel.
- **Guided Kill Switch** without Shizuku (its own independent Settings section with a live status badge) (opens Android's VPN settings
  with Always-on + block-without-VPN steps, warnings and rollback), and
  an optional Shizuku pack: system Private DNS with per-network
  Wi-Fi/cellular rules, in-app Always-on / Kill Switch with a tamper
  guard, Wi-Fi name without location permission, battery and Data
  Saver exemptions, per-app data usage, per-app background-data
  restriction, and a bare SoftAP that does not share the tunnel
  (that needs root). All Shizuku features are optional and off by
  default; the app works fully without Shizuku.
- **Diagnostics**: unified sanitized connection log, one-tap sanitized
  diagnostic report for sharing (no addresses, hosts or credentials),
  IP/DNS leak check, in-app speed test, usage statistics, profile
  health check, expiry alerts, monthly data cap, scheduling, Quick
  Settings tile, widget and per-profile shortcuts.
- **8 languages** (Arabic, English, French, Spanish, Turkish, Persian,
  Urdu, Russian) with correct RTL/LTR, Material You dynamic colors and
  a pure-black AMOLED dark theme, optional biometric/PIN app lock and
  battery saver.
- Profiles and secrets are stored encrypted on the device
  (Android Keystore), local SOCKS ports require per-session
  credentials, and nothing is sent anywhere except the servers you
  connect to and the public free-server lists you open.

### Download and install

Download the APK for your device from
[Releases](https://github.com/herokarate/hero-vpn/releases):
`hero-vpn-1.15.0-arm64-release.apk` for most modern phones, or
`hero-vpn-1.15.0-release.apk` (universal) if unsure. Android will ask
you to allow installing from your browser/files app once.

### Updates

The app checks GitHub Releases for a newer version (can be disabled),
downloads the APK matching your architecture, and verifies its size
and SHA-256 fingerprint from the release notes before opening the
system installer. See [docs/UPDATES.md](docs/UPDATES.md).

### Build from source

Requirements: JDK 17, Android SDK 35, Gradle 8.9 (wrapper included).
Native libraries are pinned with SHA-256 checks; fetch them with
`scripts/fetch-native-libs.sh`, then:

```bash
./gradlew testDebugUnitTest
./gradlew assembleRelease
```

Release signing uses your own keystore (`keystore.properties`, never
committed). See [docs/NATIVE.md](docs/NATIVE.md) for native components
and [server/README.md](server/README.md) for the optional self-hosted
server setup script.

### License

GPL-3.0. Third-party components and their licenses are listed in
[NOTICES](NOTICES).

### Privacy note

Hero VPN has no account, no analytics and no tracking. A VPN server —
yours or a free public one — can see your destination addresses and
metadata, so only connect to servers you trust for sensitive use.

---

## العربية

Hero VPN تطبيق VPN مجاني ومفتوح المصدر لأندرويد (Kotlin + Jetpack
Compose، Material 3) يجمع بروتوكولات كثيرة في تطبيق واحد، بحالات
اتصال صادقة: لا يقول «متصل» قبل نجاح المصافحة والمصادقة فعلياً،
وعدّاداته من النفق الحقيقي. **1.15.0 هو أول إصدار منشور.**

### البروتوكولات

وضع واحد نشط في كل مرة:

- **TLS/SSH** (أندرويد 10+) — نفق SSH ملفوف اختيارياً بـ TLS مع SNI
  وPayload (مباشر / Payload / مضيف SNI)، وUDP عبر udpgw. والسجل
  المنقّى يذكر مضيف SNI المستخدم فعلياً.
- **Xray** (أندرويد 10+) — روابط VMess وVLESS وTrojan وShadowsocks
  وHysteria2 مع TLS وREALITY وWebSocket وgRPC وXHTTP وKCP.
- **TUIC** — روابط `tuic://` (لصق، ملف، QR، اشتراكات).
- **OpenVPN** — ملفات `.ovpn` بشهادات مضمّنة، UDP/TCP،
  وtls-auth/tls-crypt، واسم مستخدم/كلمة مرور اختيارياً وتحديات 2FA.
- **DNS فقط** — ليس VPN: استعلامات DNS فقط تذهب لخادم تختاره
  (AdGuard لحجب الإعلانات، Google، Cloudflare، Quad9 أو IPv4 مخصص).
  لا يتغير IP ولا البلد في هذا الوضع.

ملفات TLS Tunnel المشفرة (`.tls`/`.tnl`) خاصة ولا تُستورد مباشرة؛
انسخ إعداداتها الظاهرة يدوياً في بروفايل TLS/SSH إن لم تكن مقفلة.

### الميزات

- **خوادم مجانية**: OpenVPN من شبكة [VPN Gate](https://www.vpngate.net/)
  التطوعية (مع مرآة احتياطية إن تعذر الوصول للقائمة الرسمية)، وتبويب
  VPNBook مستقل بإرشاد استيراد يدوي (التطبيق لا يجلب كلمة سره
  الدوّارة أبداً)، وV2Ray (Shadowsocks/VMess/VLESS) مدمج من قائمتين
  عامتين بوسم مصدر. فحص استجابة OpenVPN فعلي يعلّم الصامت، والأسرع
  ردّاً في المقدمة، وزر بضغطة واحدة يتصل بأسرع ردّاد TCP 443،
  والضغط على خادم يبدأ سلسلة انتقال تلقائي متنوعة (5 محاولات كحد
  أقصى). الخوادم المجانية يديرها طرف ثالث مجهول: للتجربة فقط، لا
  بنوك ولا حسابات حساسة.
- **الاتصال الذكي** يقيس بروفايلاتك عبر الأوضاع ويتصل بالأسرع
  وينتقل تلقائياً عند السقوط. اشتراكات HTTPS مع إزالة التكرار،
  وSplit Tunneling، ومسح/استيراد/مشاركة QR، وتصدير لكل بروفايل مع
  تحذير بيانات الاعتماد، ونسخة احتياطية مشفرة بكلمة مرور.
- **كل بروفايل قابل للتعديل داخل التطبيق** مع تحقق، وبقاء معرّفه
  ومفضلته وبياناته. الحذف يطلب تأكيداً، ثم يعرض صف تراجع صغيراً
  8 ثوانٍ في موضع البروفايل المحذوف نفسه داخل القائمة، يستعيد
  البروفايل وارتباطاته. ونغمات اتصال/فصل قصيرة اختيارية (مفعّلة
  افتراضياً وتحترم الصامت/الاهتزاز) ترن مرة عند الانتقالات الحقيقية فقط.
- **مشاركة الكمبيوتر**: بروكسي LAN ‏SOCKS5+HTTP يُشغَّل يدوياً ليستخدم
  كمبيوتر على نفس الشبكة نفق التليفون، ببيانات اعتماد لكل جلسة،
  واختصار في الشريط العلوي وقسم مستقل في الإعدادات. يقف فوراً إن
  انقطع النفق، ويمكنه اختيارياً الرجوع بنفس البيانات عند عودة
  النفق، ولا يعمل أبداً دون نفق.
- **Kill Switch موجَّه** دون Shizuku (يفتح إعدادات VPN في أندرويد مع
  خطوات Always-on وحجب الاتصال بلا VPN وتحذيرات وطريق رجوع)، ودعم
  حزمة Shizuku اختيارية: Private DNS على مستوى النظام بقاعدة حسب
  Wi-Fi/البيانات، ومفاتيح Always-on وKill Switch داخل التطبيق مع
  حارس تنبيه، وقراءة اسم الواي فاي دون إذن موقع، وإعفاءا البطارية
  وموفّر البيانات، واستهلاك بيانات لكل تطبيق، وتقييد بيانات خلفية
  تطبيقات مختارة، ونقطة SoftAP لا تشارك النفق (ذلك يحتاج روت).
  كلها اختيارية ومعطّلة افتراضياً، والتطبيق يعمل كاملاً دون Shizuku.
- **التشخيص**: سجل اتصال موحد منقّى، وتقرير تشخيص منقّى بضغطة
  للمشاركة (بلا عناوين ولا مضيفين ولا بيانات اعتماد)، وفحص تسرب
  IP/DNS، واختبار سرعة داخل التطبيق، وإحصاءات استخدام، وفحص صحة
  البروفايلات، وتنبيهات انتهاء، وحد بيانات شهري، وجدولة، وبلاطة
  إعدادات سريعة وWidget واختصارات لكل بروفايل.
- **8 لغات** (العربية، الإنجليزية، الفرنسية، الإسبانية، التركية،
  الفارسية، الأردية، الروسية) باتجاه RTL/LTR صحيح، وألوان Material
  You الديناميكية وثيم داكن أسود نقي AMOLED، وقفل تطبيق اختياري
  بالبصمة/PIN وموفر بطارية.
- البروفايلات والأسرار محفوظة مشفرة على الجهاز (Android Keystore)،
  ومنافذ SOCKS المحلية تتطلب بيانات اعتماد لكل جلسة، ولا يُرسل شيء
  لأي مكان عدا الخوادم التي تتصل بها وقوائم الخوادم المجانية العامة
  التي تفتحها.

### التنزيل والتثبيت

نزّل APK المناسب لجهازك من
[الإصدارات](https://github.com/herokarate/hero-vpn/releases):
‏`hero-vpn-1.15.0-arm64-release.apk` لأغلب الموبايلات الحديثة، أو
‏`hero-vpn-1.15.0-release.apk` (الشاملة) إن لم تكن متأكداً. سيطلب
أندرويد السماح بالتثبيت من المتصفح/الملفات مرة واحدة.

### التحديثات

يفحص التطبيق إصدارات GitHub بحثاً عن نسخة أحدث (يمكن إيقافه)،
وينزّل APK المناسب لمعمارية جهازك، ويتحقق من حجمه وبصمة SHA-256 في
ملاحظات الإصدار قبل فتح مثبّت النظام. انظر
[docs/UPDATES.md](docs/UPDATES.md).

### البناء من المصدر

المتطلبات: JDK 17 وAndroid SDK 35 وGradle 8.9 (الـ wrapper مضمّن).
المكتبات الأصلية مثبتة بفحص SHA-256؛ اجلبها بـ
`scripts/fetch-native-libs.sh` ثم:

```bash
./gradlew testDebugUnitTest
./gradlew assembleRelease
```

توقيع الإصدار بمفتاحك الخاص (`keystore.properties`، لا يُرفع أبداً).
انظر [docs/NATIVE.md](docs/NATIVE.md) للمكونات الأصلية و
[server/README.md](server/README.md) لسكربت إعداد سيرفرك الخاص
الاختياري.

### الترخيص

GPL-3.0. المكونات الخارجية وتراخيصها في [NOTICES](NOTICES).

### تنبيه الخصوصية

لا حساب ولا تحليلات ولا تتبع في Hero VPN. وخادم VPN — خادمك أو
مجاني عام — يستطيع رؤية عناوين وجهاتك وبياناتها الوصفية، فلا تتصل
إلا بخوادم تثق بها للاستخدام الحساس.
