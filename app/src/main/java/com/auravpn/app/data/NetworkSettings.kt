package com.auravpn.app.data

/** وضع المظهر: حسب النظام، فاتح، أو داكن AMOLED أسود نقي. */
enum class ThemeMode { SYSTEM, LIGHT, DARK_AMOLED }

/** مزوّد DNS: من البروفايل نفسه، أو مزوّد جاهز، أو عناوين مخصصة. */
enum class DnsProvider { PROFILE, CLOUDFLARE, GOOGLE, QUAD9, ADGUARD, CUSTOM }

/** وضع MTU: تلقائي (لا حقن)، الافتراضي الآمن 1280، أو قيمة مخصصة. */
enum class MtuMode { AUTO, DEFAULT_1280, CUSTOM }

/** حدود MTU المقبولة لقيمة مخصصة. */
const val MTU_MIN = 576
const val MTU_MAX = 1500
const val MTU_DEFAULT = 1280

/**
 * تحقق صارم من عنوان IPv4: أربع خانات عشرية 0..255، بلا مسافات،
 * وبلا أصفار بادئة (مثل 01) حتى لا تُفسَّر كثماني في بعض الأنظمة.
 */
fun isValidIpv4(value: String): Boolean {
    if (value.isEmpty() || value.length > 15) return false
    val parts = value.split('.')
    if (parts.size != 4) return false
    for (part in parts) {
        if (part.isEmpty() || part.length > 3) return false
        if (!part.all { it in '0'..'9' }) return false
        if (part.length > 1 && part[0] == '0') return false
        if (part.toInt() > 255) return false
    }
    return true
}

/**
 * خوادم DNS الفعلية حسب المزوّد. PROFILE ترجع قائمة فارغة (تعني:
 * اترك DNS البروفايل كما هو)، وCUSTOM ترجع العناوين الصالحة فقط
 * (بعد قصّ المسافات وإزالة التكرار مع حفظ الترتيب).
 */
fun effectiveDnsServers(
    provider: DnsProvider,
    customPrimary: String,
    customSecondary: String
): List<String> = when (provider) {
    DnsProvider.PROFILE -> emptyList()
    DnsProvider.CLOUDFLARE -> listOf("1.1.1.1", "1.0.0.1")
    DnsProvider.GOOGLE -> listOf("8.8.8.8", "8.8.4.4")
    DnsProvider.QUAD9 -> listOf("9.9.9.9", "149.112.112.112")
    DnsProvider.ADGUARD -> listOf("94.140.14.14", "94.140.15.15")
    DnsProvider.CUSTOM -> listOf(customPrimary, customSecondary)
        .map { it.trim() }
        .filter { isValidIpv4(it) }
        .distinct()
}

/**
 * MTU الفعلي: AUTO ترجع null (تعني: لا تحقن MTU واترك الأصل/التلقائي)،
 * DEFAULT_1280 ترجع 1280، وCUSTOM تُقيَّد داخل [MTU_MIN]..[MTU_MAX].
 */
fun effectiveMtu(mode: MtuMode, customMtu: Int): Int? = when (mode) {
    MtuMode.AUTO -> null
    MtuMode.DEFAULT_1280 -> MTU_DEFAULT
    MtuMode.CUSTOM -> customMtu.coerceIn(MTU_MIN, MTU_MAX)
}
