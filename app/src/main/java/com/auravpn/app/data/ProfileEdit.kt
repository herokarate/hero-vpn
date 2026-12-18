package com.auravpn.app.data

import com.auravpn.app.ui.L10n

/**
 * تعديل بروفايل محفوظ داخل التطبيق (1.15.0): كل تعديل يبني نسخة
 * بنفس الـ id عبر copy، فيُحفظ فوق البروفايل نفسه في مخزنه المشفر
 * وتبقى المفضلة والانتهاء والجدولة والاختصار كما هي. التحقق كامل
 * قبل الحفظ برسائل عربية لا تحتوي أي سر، ولا يُسجَّل أي محتوى.
 */

/** تحليل قائمة DNS مكتوبة بفواصل/مسافات إلى قائمة نظيفة. */
fun parseDnsList(text: String): List<String> {
    val list = text.split(',', ' ', '\n', ';')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
    list.forEach { entry ->
        require(isValidIpv4(entry) || Hostname.isValid(entry)) {
            L10n.t("قيمة DNS غير صالحة: اكتب عنوان IP أو اسم مضيف صحيحاً.")
        }
    }
    return list
}

/**
 * تعديل رابط Xray/TUIC والاسم وDNS مع الحفاظ على id وتجاوز SNI.
 * الاسم الفارغ يأخذ اسم الرابط الجديد. تغيير الرابط نفسه يزيل
 * علم «مجاني»: البروفايل صار خادم المستخدم فلا يبقى قابلاً
 * لتنظيف التراكم التلقائي؛ تغيير الاسم/DNS فقط يبقيه كما هو.
 */
fun XrayProfile.withEditedLink(
    newName: String,
    newLink: String,
    dnsText: String? = null
): XrayProfile {
    val trimmedLink = newLink.trim()
    val parsed = XrayLinkParser.parse(trimmedLink)
    val updated = copy(
        name = newName.trim().ifEmpty { parsed.name },
        link = trimmedLink,
        freeSource = freeSource && trimmedLink == link,
        dns = dnsText?.let { parseDnsList(it) } ?: dns
    )
    updated.validate()
    return updated
}

/**
 * هل سيزيل حفظ هذا النص علمي «مجاني»/توافق TLS القديم؟
 * خطّاف لواجهة التعديل لعرض تنبيه قبل الحفظ: تغيير نص config
 * لبروفايل مجاني يحوّله لبروفايل خاص. آمن على نص وسيط غير
 * مكتمل أثناء الكتابة (لا تحليل كامل هنا).
 */
fun OpenVpnProfile.editWillClearFreeFlags(newConfig: String): Boolean =
    (freeSource || legacyTlsCompat) &&
        OpenVpnProfile.normalizeConfigText(newConfig) !=
        OpenVpnProfile.normalizeConfigText(config)

/**
 * تعديل نص config ‏OpenVPN والاسم وDNS مع الحفاظ على id وبيانات
 * الدخول. بيانات <auth-user-pass> inline إن أضافها المستخدم في
 * النص تُنقل لحقليها المشفرين وتُزال من النص كما عند الاستيراد.
 *
 * فصل العلمين عند التعديل: تغيير نص config يعني أن البروفايل لم
 * يعد الخادم المجاني كما صدر، فيُزال freeSource (مهلات قصيرة/
 * حذف تلقائي) ويُزال legacyTlsCompat (خفض TLS) معاً، إلا إن حمل
 * النص الجديد علامة التوافق صراحة فيبقى الخفض وحده بلا «مجاني».
 * تغيير الاسم/DNS/بيانات الدخول فقط يبقي العلمين كما هما لأنه
 * نفس الخادم المجاني.
 */
fun OpenVpnProfile.withEditedConfig(
    newName: String,
    newConfig: String,
    dnsText: String? = null
): OpenVpnProfile {
    val info = OpenVpnConfigParser.parse(newConfig)
    val hasInline = info.inlineUsername.isNotEmpty() ||
        info.inlinePassword.isNotEmpty()
    val normalized = OpenVpnProfile.normalizeConfigText(newConfig)
    val markerInNew = OpenVpnProfile.hasLegacyTlsMarker(newConfig)
    val configChanged = normalized !=
        OpenVpnProfile.normalizeConfigText(config)
    val updated = copy(
        name = newName.trim().ifEmpty { info.suggestedName },
        legacyTlsCompat = if (configChanged) {
            markerInNew
        } else {
            legacyTlsCompat || markerInNew
        },
        freeSource = freeSource && !configChanged,
        config = normalized,
        username = if (hasInline) info.inlineUsername else username,
        password = if (hasInline) info.inlinePassword else password,
        dns = dnsText?.let { parseDnsList(it) } ?: dns
    )
    updated.validate()
    return updated
}

/**
 * بصمات TOFU بعد تعديل TLS/SSH: تغيير host أو بورت TLS يُبطل بصمة
 * الشهادة، وتغيير host أو بورت SSH يُبطل بصمة مفتاح المضيف، حتى لا
 * يفشل الاتصال التالي على بصمة سيرفر لم يعد هو المقصود. تُحفظ
 * البصمات كما هي إن لم يتغير ما ترتبط به.
 */
fun SshProfile.withFingerprintsAfterEdit(edited: SshProfile): SshProfile {
    require(edited.id == id) { L10n.t("تعديل بروفايل بمعرّف مختلف غير مسموح.") }
    return edited.copy(
        tlsCertFingerprintSha256 =
            if (edited.host != host || edited.tlsPort != tlsPort) ""
            else edited.tlsCertFingerprintSha256,
        hostKeyFingerprint =
            if (edited.host != host || edited.sshPort != sshPort) ""
            else edited.hostKeyFingerprint
    )
}
