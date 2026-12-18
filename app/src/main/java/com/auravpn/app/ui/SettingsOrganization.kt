package com.auravpn.app.ui

/**
 * خريطة أقسام الإعدادات الرئيسية بترتيب الاستخدام.
 * العنوان والوصف يخبران المستخدم بمحتوى القسم قبل فتحه،
 * وShizuku قسم مستقل تماماً لا داخل الأمان.
 */
internal data class SettingsGroupInfo(
    val id: String,
    val title: String,
    val subtitle: String,
    val keywords: String
) {
    fun matches(query: String): Boolean {
        val q = query.trim().lowercase()
        return q.isEmpty() ||
            title.lowercase().contains(q) ||
            subtitle.lowercase().contains(q) ||
            keywords.lowercase().contains(q)
    }
}

internal val SETTINGS_GROUPS: List<SettingsGroupInfo> = listOf(
    SettingsGroupInfo(
        "connection",
        "الاتصال والتشغيل التلقائي",
        "إعادة الاتصال والتشغيل عند الفتح والإقلاع وتوفير البطارية",
        "اتصال تلقائي إعادة تشغيل بطارية connection auto reconnect boot battery saver"
    ),
    SettingsGroupInfo(
        "network",
        "الشبكة وDNS",
        "DNS وMTU وتقسيم النفق وقواعد Wi-Fi والبيانات",
        "شبكة dns mtu split واي فاي قواعد network wifi rules tunnel"
    ),
    SettingsGroupInfo(
        "share",
        "مشاركة الاتصال مع كمبيوتر",
        "بروكسي الشبكة المحلية للكمبيوتر أثناء اتصال النفق",
        "مشاركة كمبيوتر بروكسي شبكة محلية نقطة اتصال socks http lan proxy share computer hotspot"
    ),
    SettingsGroupInfo(
        "appearance",
        "المظهر واللغة",
        "الثيم والأسود النقي ولغة الواجهة",
        "مظهر لغة داكن فاتح أسود amoled theme language dark light appearance"
    ),
    SettingsGroupInfo(
        "feedback",
        "الأصوات والاهتزاز",
        "أصوات واهتزاز الاتصال والحذف والمشاركة وقوة الاهتزاز",
        "أصوات صوت اهتزاز حذف مشاركة لمس قوة sounds vibration haptic delete share touch strength"
    ),
    SettingsGroupInfo(
        "tools",
        "البروفايلات والأدوات",
        "صحة البروفايلات والانتهاء وحد البيانات والجدولة وQR",
        "أدوات qr صحة بروفايلات انتهاء حد بيانات اختصارات جدولة tools health expiry cap shortcuts schedule profiles"
    ),
    SettingsGroupInfo(
        "security",
        "الأمان والنسخ الاحتياطي",
        "قفل التطبيق وKill Switch الموجّه والنسخة الاحتياطية المشفرة",
        "أمان قفل بصمة نسخة احتياطية security lock fingerprint backup kill switch always-on"
    ),
    SettingsGroupInfo(
        "shizuku",
        "Shizuku — صلاحيات نظام اختيارية",
        "Private DNS وVPN الدائم واستهلاك التطبيقات وSoftAP",
        "shizuku شيزوكو صلاحيات نظام private dns always-on lockdown softap netstats shell"
    ),
    SettingsGroupInfo(
        "diagnostics",
        "التشخيص والسجل",
        "IP والدولة والبينغ والسرعة والاستخدام والسجل المنقّى",
        "تشخيص سجل سرعة استخدام ip ping تسريب diagnostics log speed usage leak"
    ),
    SettingsGroupInfo(
        "about",
        "التحديثات وحول التطبيق",
        "تحديثات Hero VPN والإصدار والتراخيص والخصوصية",
        "تحديث حول إصدار تراخيص خصوصية update about version licenses privacy"
    )
)

internal fun settingsGroup(id: String): SettingsGroupInfo =
    SETTINGS_GROUPS.first { it.id == id }

internal fun anySettingsGroupMatches(query: String): Boolean =
    SETTINGS_GROUPS.any { it.matches(query) }

/** مطوي افتراضياً؛ البحث يفتح المطابق؛ الفتح اليدوي/الموجَّه محفوظ بالحالة. */
internal fun settingsGroupExpanded(
    id: String,
    query: String,
    expandedState: Map<String, Boolean>
): Boolean = if (query.isNotBlank()) {
    settingsGroup(id).matches(query)
} else {
    expandedState[id] ?: false
}
