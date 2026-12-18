# سيرفر Hero VPN — دليل الإعداد

> تطبيق Hero VPN لأندرويد لم يعد يحتوي WireGuard منذ 1.15.0؛ قسم WireGuard في هذا السكربت يبقى لعملاء WireGuard آخرين فقط، وملف `hero-wireguard.conf` لا يُستورد في Hero VPN.


سكربت `setup-hero-server.sh` يجهّز على سيرفر أوبونتو واحد (ARM64 أو x86_64)
الخدمات الثلاث التي يتصل بها Hero VPN، ويكتب ملفات عميل جاهزة للاستيراد:

| الخدمة | المنفذ | وضع التطبيق | ملف العميل |
|---|---|---|---|
| SSH داخل غلاف TLS ‏(stunnel) + udpgw محلي | 443/tcp | TLS/SSH | `/root/hero-profile.json` |
| VLESS + REALITY عبر Xray-core | 8443/tcp | VMess/VLESS | `/root/hero-vless.txt` |
| WireGuard | 51820/udp | WireGuard | `/root/hero-wireguard.conf` |

منفذ Xray ليس 443 لأن stunnel يشغله؛ REALITY يعمل على 8443 بشكل طبيعي.
VMess غير مضاف على السيرفر عمداً: VLESS/REALITY يغني عنه، وإضافة VMess
تعني منفذاً وإعداداً إضافيين بلا مكسب. التطبيق نفسه ما زال يقبل روابط
VMess من مزوّدين آخرين.

## ماذا يفعل السكربت؟

- **SSH/TLS**: مستخدم نفق محدود (`hero` افتراضياً) بدون shell وبدون TTY،
  مسموح له بتمرير TCP فقط عبر OpenSSH. غلاف stunnel على 443 بشهادة ذاتية
  التوقيع EC P-256، وبصمتها تدخل البروفايل ليتحقق التطبيق منها (pinning).
  ‏`badvpn-udpgw` يبنى من مصدر مثبّت الإصدار (1.999.130) ويعمل على
  `127.0.0.1:7300` فقط لتمرير UDP عبر قناة SSH.
- **Xray**: ينزّل Xray-core بإصدار مثبّت (26.11.9، مطابق لنواة التطبيق)
  من إصدارات XTLS الرسمية ويتحقق من بصمة SHA-256 قبل التثبيت، للمعماريتين
  ARM64 وx86_64. يولّد UUID ومفاتيح x25519 وshortId، ويشغّل
  VLESS+REALITY ‏(flow: xtls-rprx-vision) كمستخدم نظام محدود `hero-xray`
  بصلاحيات systemd مقيدة. اسم التمويه الافتراضي `dl.google.com`
  (قابل للتغيير بـ `HERO_REALITY_SNI`).
- **WireGuard**: مفاتيح سيرفر وعميل واحد مبدئياً (`10.8.0.2`)،
  تفعيل `ip_forward` وNAT ‏(MASQUERADE) على واجهة الخروج الافتراضية،
  وخدمة `wg-quick@wg0`. كونفج العميل بـ MTU 1280 الآمن.
- **الجدار الناري**: ufw برفض الوارد افتراضياً وفتح SSH و443/tcp
  و8443/tcp و51820/udp فقط. ولأن صور Oracle Ubuntu تأتي بقواعد iptables
  فيها REJECT قد يحجب المنافذ رغم ufw، يضيف السكربت قواعد ACCEPT صريحة
  عبر خدمة `hero-firewall` تعمل عند الإقلاع، ويفتح SSH أولاً حتى لا
  تُقفل خارج السيرفر.
- **ملفات العميل**: الثلاثة بصلاحيات 600 في `/root`، ولا تُطبع محتوياتها
  في مخرجات السكربت أبداً — أسماء الملفات فقط.
- **تحقق بعد التثبيت**: حالة كل خدمة واستماع كل منفذ وواجهة wg0،
  ويخرج السكربت بخطأ إن فشل أي فحص.

السكربت idempotent: إعادة تشغيله تعيد استخدام بيانات الاعتماد والمفاتيح
والشهادة نفسها. لتدوير كل بيانات الاعتماد (SSH وXray وWireGuard) وإلغاء
ملفات العميل القديمة:

```bash
sudo bash setup-hero-server.sh --rotate
```

## إعداد Oracle Cloud Always Free (الخطوات الكاملة)

1. أنشئ حساب Oracle Cloud واختر منطقة قريبة (مثل Frankfurt) — منطقة
   الحساب الأساسية لا تتغير بعدها، وموارد Always Free تكون فيها.
2. أنشئ Instance بصورة **Ubuntu 24.04** وشكل Ampere A1 ‏(ARM64) ضمن
   حدود Always Free، واحفظ مفتاح SSH الذي تولّده Oracle أو ارفع مفتاحك.
   اسم مستخدم الدخول الافتراضي في صور أوبونتو هو `ubuntu`.
3. **افتح المنافذ في VCN قبل أي شيء آخر** — فتحها على السيرفر وحده لا
   يكفي في Oracle. من لوحة التحكم: Networking ← Virtual Cloud Networks
   ← شبكتك ← Security Lists ← Default Security List ← Add Ingress Rules،
   وأضف (Source CIDR: ‏`0.0.0.0/0`):
   - TCP ‏443
   - TCP ‏8443
   - UDP ‏51820
   
   ‏(منفذ SSH ‏22 مفتوح افتراضياً في القائمة الافتراضية.) أو استخدم
   Network Security Group واربطه بالـ Instance بنفس القواعد.
4. ادخل بالـ SSH وشغّل السكربت:

```bash
ssh -i <مفتاحك> ubuntu@<IP-السيرفر>
# انسخ السكربت من جهازك أولاً:
# scp -i <مفتاحك> setup-hero-server.sh ubuntu@<IP-السيرفر>:~/
sudo bash setup-hero-server.sh
```

   السكربت يكتشف الـ IP العام تلقائياً. لاسم نطاق خاص:
   `sudo HERO_PUBLIC_HOST=vpn.example.com bash setup-hero-server.sh`
   بعد توجيه سجل A إلى IP السيرفر.
5. **استرجع ملفات العميل بأمان** من جهازك الشخصي (لا ترسلها في محادثات
   ولا ترفعها لأي مكان عام):

```bash
scp -i <مفتاحك> ubuntu@<IP-السيرفر>:/tmp/hero-files/hero-profile.json .
```

   ملفات العميل في `/root` وصلاحياتها 600، فانسخها أولاً داخل السيرفر
   إلى مكان يقرأه مستخدمك ثم احذف النسخة:

```bash
sudo mkdir -p /tmp/hero-files
sudo cp /root/hero-profile.json /root/hero-vless.txt /root/hero-wireguard.conf /tmp/hero-files/
sudo chown -R ubuntu /tmp/hero-files
# بعد النقل بـ scp إلى جهازك:
rm -rf /tmp/hero-files
```

6. استورد في Hero VPN: بروفايل SSH/TLS من `hero-profile.json`، أو الصق
   رابط `vless://` من `hero-vless.txt` في وضع VMess/VLESS، أو استورد
   `hero-wireguard.conf` في عميل WireGuard آخر (لا في Hero VPN). جرّب أوضاع Hero VPN وتأكد أن الـ IP
   يتغير إلى IP السيرفر.

## قبل التشغيل (عام)

- أوبونتو 22.04 أو 24.04 بصلاحية root، ويفضّل أن يكون نظيفاً.
- تأكد أن شروط مزوّد الاستضافة تسمح بتشغيل VPN/SSH tunneling.
- إن كان منفذ SSH الإداري عندك غير 22، مرّره حتى لا يقفله الجدار الناري:
  `sudo HERO_ADMIN_SSH_PORT=2222 HERO_SSH_PORT=2222 bash setup-hero-server.sh`
  السكربت لا يغيّر منفذ استماع sshd نفسه حتى لا يقطع وصولك؛
  `HERO_SSH_PORT` يجب أن يطابق المنفذ الفعلي الذي يستمع عليه sshd.
- متغيرات البيئة بصيغة `HERO_*` (انظر رأس السكربت)؛ والقديمة `AURA_*`
  ما زالت مقبولة كـ fallback لمتغيرات SSH/TLS.
- منافذ قابلة للتغيير: `HERO_TLS_PORT` و`HERO_XRAY_PORT` و`HERO_WG_PORT`
  — إن غيّرتها افتح القيم الجديدة في VCN أيضاً.

## التحقق بعد الإعداد

```bash
systemctl status ssh hero-stunnel hero-udpgw hero-xray wg-quick@wg0
ufw status
ss -tlnp | grep -E ':(22|443|8443)\b'
ss -ulnp | grep 51820
wg show wg0
```

إن لم تصل الاتصالات من الهاتف رغم عمل الخدمات، فالسبب الأرجح في Oracle
هو نسيان فتح المنافذ في Security List/NSG (خطوة 3 أعلاه).

## أمان وتشغيل

- ملفات العميل أسرار كاملة: من يملك أيّاً منها يستطيع استخدام النفق على
  حساب باندويث السيرفر. لا تنشرها ولا تضمّنها في أي APK.
- للسيرفرات المجانية العامة لا توزّع ملفات عميل واحدة مشتركة؛ يلزم حساب
  لكل مستخدم مع حدود اتصالات/سرعة وسياسة إساءة وخصوصية معلنة
  (انظر `docs/ARCHITECTURE.md`).
- حدّث النظام بانتظام (`apt update && apt upgrade`)، وراقب استهلاك
  الباندويث عند المزوّد. في Oracle راقب أيضاً قواعد استرداد الـ Instances
  الخاملة في Always Free.
- فكّر في fail2ban لبورت SSH إن كان مفتوحاً للعالم، مع قائمة سماح
  لعنوانك حتى لا تقفل نفسك خارجاً.
- لإيقاف الخدمات: `systemctl disable --now hero-stunnel hero-udpgw hero-xray wg-quick@wg0`
  وحذف مستخدم النفق `userdel -r hero`.
