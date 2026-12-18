package com.auravpn.app.shizuku

import android.content.Context
import kotlin.system.exitProcess

/**
 * خدمة Shizuku UserService: تُنشأ داخل عملية shell (أو root إن كان
 * Shizuku يعمل به) وتُنفّذ أوامر نظام محدودة يبنيها ShizukuManager.
 *
 * تحذير صيانة: هذا الكلاس يُحمَّل في عملية Shizuku، فلا يعتمد على أي
 * مكوّن من التطبيق (لا Compose ولا إعدادات ولا سجلات) حتى لا ينهار
 * تحميله هناك. أبقِه خفيفاً ومستقلاً.
 */
class HeroShellService : IHeroShellService.Stub {

    @Suppress("unused")
    constructor() : super()

    @Suppress("unused")
    constructor(context: Context) : super()

    override fun exec(command: String): String {
        return try {
            val process = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().readText()
            val code = process.waitFor()
            output + "\n__EXIT__=" + code
        } catch (e: Exception) {
            "\n__EXIT__=-1"
        }
    }

    override fun destroy() {
        exitProcess(0)
    }
}
