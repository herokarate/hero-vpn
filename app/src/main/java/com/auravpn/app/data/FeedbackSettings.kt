package com.auravpn.app.data

/**
 * أحداث التفاعل الملموس: صوت و/أو اهتزاز قصير يؤكد حدثاً مهماً
 * دون النظر للشاشة. ليست لكل ضغطة؛ أحداث ذات معنى فقط حتى لا
 * تتحول إلى إزعاج.
 */
enum class FeedbackEvent {
    /** نجاح اتصال مؤكد (أو عودة نفق بعد سقوط مؤقت). */
    CONNECTED,

    /** فصل نهائي/يدوي، لا سقوط مؤقت مع إعادة اتصال. */
    DISCONNECTED,

    /** حذف بروفايل بعد تأكيده فعلاً. */
    DELETED,

    /** استرجاع بروفايل بزر التراجع. */
    RESTORED,

    /** تشغيل مشاركة الكمبيوتر فعلياً. */
    SHARE_ON,

    /** إيقاف مشاركة الكمبيوتر نهائياً (يدوي/تلقائي/فصل نهائي). */
    SHARE_OFF,

    /** نبضة خفيفة جداً عند ضغط زر اتصال رئيسي/بطاقة بروفايل. */
    TAP,

    /** نجاح خفيف: استيراد QR أو حفظ بروفايل. */
    SUCCESS,

    /** فشل اتصال نهائي بعد انتهاء المحاولات/السلسلة. */
    FAILURE
}

/** قوة اهتزاز عامة تطبق على كل اهتزاز التطبيق. */
enum class VibrationStrength(val amplitudeScale: Double) {
    LIGHT(0.45),
    MEDIUM(0.75),
    STRONG(1.0)
}

/**
 * إعدادات الأصوات والاهتزاز. الافتراضي مفعّل باعتدال بطلب
 * المستخدم، وكل مجموعة قابلة للإيقاف وحدها. الأصوات تحترم
 * صامت/اهتزاز الهاتف دائماً (في المشغّل)، والاهتزاز لا يحدث
 * إن أوقفه المستخدم من هنا.
 */
data class FeedbackSettings(
    /** نغمتا الاتصال والفصل (المفتاح الأصلي قبل نظام الاهتزاز). */
    val connectionSounds: Boolean = true,
    /** اهتزاز الاتصال والفصل. */
    val connectionVibration: Boolean = true,
    /** صوت واهتزاز حذف البروفايل واسترجاعه. */
    val deleteFeedback: Boolean = true,
    /** صوت واهتزاز تشغيل/إيقاف مشاركة الكمبيوتر. */
    val shareFeedback: Boolean = true,
    /** نبضات اللمس الخفيفة: زر الاتصال، نجاح الحفظ/الاستيراد، تنبيه الفشل. */
    val touchFeedback: Boolean = true,
    /** قوة كل الاهتزاز. */
    val vibrationStrength: VibrationStrength = VibrationStrength.MEDIUM
) {
    /** هل يصدر لهذا الحدث صوت أصلاً (قبل فحص وضع الهاتف)؟ */
    fun allowsSound(event: FeedbackEvent): Boolean = when (event) {
        FeedbackEvent.CONNECTED, FeedbackEvent.DISCONNECTED ->
            connectionSounds
        FeedbackEvent.DELETED, FeedbackEvent.RESTORED -> deleteFeedback
        FeedbackEvent.SHARE_ON, FeedbackEvent.SHARE_OFF -> shareFeedback
        // النبضات والنجاح والفشل اهتزاز فقط؛ صوت لها سيزعج
        FeedbackEvent.TAP, FeedbackEvent.SUCCESS,
        FeedbackEvent.FAILURE -> false
    }

    /** هل يهتز الهاتف لهذا الحدث؟ */
    fun allowsVibration(event: FeedbackEvent): Boolean = when (event) {
        FeedbackEvent.CONNECTED, FeedbackEvent.DISCONNECTED ->
            connectionVibration
        FeedbackEvent.DELETED, FeedbackEvent.RESTORED -> deleteFeedback
        FeedbackEvent.SHARE_ON, FeedbackEvent.SHARE_OFF -> shareFeedback
        FeedbackEvent.TAP, FeedbackEvent.SUCCESS,
        FeedbackEvent.FAILURE -> touchFeedback
    }
}
