package com.auravpn.app.data

/**
 * بروفايلات خوادم مجانية مؤقتة في الذاكرة فقط.
 *
 * طلب أحمد صريح: محاولات السلسلة التلقائية لا تظهر في
 * «بروفايلاتي». قبل ذلك كانت كل محاولة تُحفظ بروفايلاً مشفراً
 * قبل الاتصال، فامتلأت القائمة بخوادم لم يضغط عليها ولم
 * تنجح قط. الآن المرشح يعيش هنا أثناء المحاولة فقط، والخدمة
 * تقرأه من الذاكرة (نفس العملية)، ولا يُحفظ في المخزن إلا
 * الذي نجح اتصاله فعلاً، مرة واحدة.
 *
 * لا ينجو من قتل العملية قصداً: محاولة لم تنجح بعد لا تستحق
 * استعادة، وإن نجحت حُفظت قبل ذلك في المخزن المشفر.
 */
object EphemeralProfiles {

    private val openVpn = mutableMapOf<String, OpenVpnProfile>()
    private val xray = mutableMapOf<String, XrayProfile>()

    @Synchronized
    fun registerOpenVpn(profile: OpenVpnProfile) {
        openVpn[profile.id] = profile
    }

    @Synchronized
    fun registerXray(profile: XrayProfile) {
        xray[profile.id] = profile
    }

    @Synchronized
    fun openVpnById(id: String): OpenVpnProfile? = openVpn[id]

    @Synchronized
    fun xrayById(id: String): XrayProfile? = xray[id]

    /**
     * أخذ بروفايل OpenVPN المؤقت لحفظه بعد نجاح اتصاله:
     * يُزال من السجل ويُرجع مرة واحدة فقط، فتكرار إشارة
     * النجاح لا يكرر الحفظ. null إن لم يكن مؤقتاً أصلاً
     * (محفوظ من قبل) أو حُفظ قبلاً.
     */
    @Synchronized
    fun takeOpenVpnForPersist(id: String): OpenVpnProfile? =
        openVpn.remove(id)

    /** نفس [takeOpenVpnForPersist] لبروفايل Xray حر. */
    @Synchronized
    fun takeXrayForPersist(id: String): XrayProfile? =
        xray.remove(id)

    /** نسيان مؤقتات سلسلة انتهت بالفشل/الإلغاء. */
    @Synchronized
    fun forgetOpenVpn(ids: Collection<String>) {
        ids.forEach { openVpn.remove(it) }
    }

    @Synchronized
    fun forgetXray(id: String) {
        xray.remove(id)
    }

    @Synchronized
    internal fun clearForTest() {
        openVpn.clear()
        xray.clear()
    }
}

/**
 * تنظيف تراكم البروفايلات الحرة التي لم تنجح قط (مرة واحدة
 * عند الترقية): بروفايل حر بلا أي استهلاك مسجل في
 * [UsageStatsStore] لم يقم نفقه فعلياً على الأرجح — الخدمة
 * تسجل الاستهلاك أثناء الاتصال الناجح، والاحتفاظ 62 يوماً
 * أطول من عمر الميزة. المحمي لا يُمس: مفضلة/مجدول/متصل/
 * آخر اتصال/مختار، والخاص لا يدخل أصلاً (freeSource وحده).
 * نقي وقابل للاختبار.
 */
object FreeProfileCleanup {

    fun neverSucceededIds(
        freeProfileIds: List<String>,
        usedProfileIds: Set<String>,
        protectedIds: Set<String>
    ): List<String> = freeProfileIds.filter { id ->
        id !in usedProfileIds && id !in protectedIds
    }
}
