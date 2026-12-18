package com.auravpn.app.update

import com.auravpn.app.update.UpdateChecker.AppVersion
import com.auravpn.app.update.UpdateChecker.CheckOutcome
import com.auravpn.app.update.UpdateChecker.ReleaseAsset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * اختبارات منطق التحديث النقي بنماذج JSON محلية فقط، بلا شبكة.
 */
class UpdateCheckerTest {

    // ---------------- تحليل الإصدارات ومقارنتها ----------------

    @Test
    fun `parseVersion supports tag formats`() {
        assertEquals(AppVersion(1, 9, 0), UpdateChecker.parseVersion("Hero-VPN-1.9.0"))
        assertEquals(AppVersion(1, 9, 0), UpdateChecker.parseVersion("hero-vpn-1.9.0"))
        assertEquals(AppVersion(1, 9, 0), UpdateChecker.parseVersion("v1.9.0"))
        assertEquals(AppVersion(1, 9, 0), UpdateChecker.parseVersion("V1.9.0"))
        assertEquals(AppVersion(1, 9, 0), UpdateChecker.parseVersion("1.9.0"))
        assertEquals(AppVersion(1, 9, 0), UpdateChecker.parseVersion("1.9"))
        assertEquals(AppVersion(2, 0, 1), UpdateChecker.parseVersion(" v2.0.1 "))
        assertEquals(AppVersion(1, 10, 0), UpdateChecker.parseVersion("Hero-VPN-1.10.0-beta"))
    }

    @Test
    fun `parseVersion rejects garbage`() {
        assertNull(UpdateChecker.parseVersion(null))
        assertNull(UpdateChecker.parseVersion(""))
        assertNull(UpdateChecker.parseVersion("latest"))
        assertNull(UpdateChecker.parseVersion("Hero-VPN-"))
        assertNull(UpdateChecker.parseVersion("1"))
        assertNull(UpdateChecker.parseVersion("1.9.x"))
        assertNull(UpdateChecker.parseVersion("release-1.9.0"))
        assertNull(UpdateChecker.parseVersion("1.9.0.1"))
    }

    @Test
    fun `version comparison is numeric`() {
        assertTrue(AppVersion(1, 10, 0) > AppVersion(1, 9, 9))
        assertTrue(AppVersion(2, 0, 0) > AppVersion(1, 99, 99))
        assertTrue(AppVersion(1, 9, 1) > AppVersion(1, 9, 0))
        assertEquals(0, AppVersion(1, 9, 0).compareTo(AppVersion(1, 9, 0)))
        assertEquals("1.9.0", AppVersion(1, 9, 0).toString())
    }

    // ---------------- تحليل استجابة GitHub ----------------

    private val sampleJson = """
        {
          "tag_name": "Hero-VPN-1.10.0",
          "name": "Hero VPN 1.10.0",
          "body": "تحسينات جديدة.\nSHA-256: hero-vpn-1.10.0-arm64-release.apk aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
          "html_url": "https://github.com/herokarate/hero-vpn/releases/tag/Hero-VPN-1.10.0",
          "draft": false,
          "prerelease": false,
          "assets": [
            {
              "name": "hero-vpn-1.10.0-arm64-release.apk",
              "browser_download_url": "https://github.com/herokarate/hero-vpn/releases/download/Hero-VPN-1.10.0/hero-vpn-1.10.0-arm64-release.apk",
              "size": 34000000,
              "content_type": "application/vnd.android.package-archive"
            },
            {
              "name": "hero-vpn-1.10.0-release.apk",
              "browser_download_url": "https://github.com/herokarate/hero-vpn/releases/download/Hero-VPN-1.10.0/hero-vpn-1.10.0-release.apk",
              "size": 92000000,
              "digest": "sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
            }
          ]
        }
    """.trimIndent()

    @Test
    fun `parseReleaseJson parses full release`() {
        val release = UpdateChecker.parseReleaseJson(sampleJson)!!
        assertEquals("Hero-VPN-1.10.0", release.tag)
        assertEquals(AppVersion(1, 10, 0), release.version)
        assertEquals("Hero VPN 1.10.0", release.title)
        assertTrue(release.notes.contains("تحسينات"))
        assertEquals(2, release.assets.size)
        // بصمة arm64 من سطر الملاحظات، وبصمة الشاملة من digest
        assertEquals("a".repeat(64), release.assets[0].sha256)
        assertEquals("b".repeat(64), release.assets[1].sha256)
        assertEquals(34_000_000L, release.assets[0].sizeBytes)
    }

    @Test
    fun `parseReleaseJson rejects draft prerelease and broken payloads`() {
        assertNull(UpdateChecker.parseReleaseJson("not json"))
        assertNull(UpdateChecker.parseReleaseJson("{}"))
        assertNull(
            UpdateChecker.parseReleaseJson(
                sampleJson.replace("\"draft\": false", "\"draft\": true")
            )
        )
        assertNull(
            UpdateChecker.parseReleaseJson(
                sampleJson.replace("\"prerelease\": false", "\"prerelease\": true")
            )
        )
        assertNull(
            UpdateChecker.parseReleaseJson(
                sampleJson.replace("Hero-VPN-1.10.0\"", "nightly\"")
            )
        )
    }

    @Test
    fun `extractSha256FromNotes matches per asset`() {
        val notes = """
            hero-vpn-1.10.0-arm64-release.apk ${"a".repeat(64)}
            hero-vpn-1.10.0-release.apk ${"b".repeat(64)}
        """.trimIndent()
        assertEquals(
            "a".repeat(64),
            UpdateChecker.extractSha256FromNotes(
                notes, "hero-vpn-1.10.0-arm64-release.apk"
            )
        )
        assertEquals(
            "b".repeat(64),
            UpdateChecker.extractSha256FromNotes(
                notes, "hero-vpn-1.10.0-release.apk"
            )
        )
        // بصمة وحيدة بلا اسم ملف تُقبل
        assertEquals(
            "c".repeat(64),
            UpdateChecker.extractSha256FromNotes(
                "SHA-256: ${"c".repeat(64)}", "any.apk"
            )
        )
        // بصمات متعددة بلا أسماء: لا تخمين
        assertNull(
            UpdateChecker.extractSha256FromNotes(
                "${"a".repeat(64)}\n${"b".repeat(64)}", "any.apk"
            )
        )
        assertNull(UpdateChecker.extractSha256FromNotes("", "any.apk"))
        assertNull(UpdateChecker.extractSha256FromNotes("لا بصمة هنا", "any.apk"))
    }

    // ---------------- اختيار الأصل ----------------

    private fun asset(name: String, url: String? = null, size: Long = 10_000_000) =
        ReleaseAsset(
            name = name,
            downloadUrl = url
                ?: "https://github.com/herokarate/hero-vpn/releases/download/x/$name",
            sizeBytes = size
        )

    @Test
    fun `selectAsset prefers device abi then universal then generic`() {
        val assets = listOf(
            asset("hero-vpn-1.10.0-release.apk"),
            asset("hero-vpn-1.10.0-universal-release.apk"),
            asset("hero-vpn-1.10.0-arm64-v8a-release.apk"),
            asset("hero-vpn-1.10.0-x86_64-release.apk")
        )
        assertEquals(
            "hero-vpn-1.10.0-arm64-v8a-release.apk",
            UpdateChecker.selectAsset(assets, listOf("arm64-v8a", "armeabi-v7a"))?.name
        )
        assertEquals(
            "hero-vpn-1.10.0-x86_64-release.apk",
            UpdateChecker.selectAsset(assets, listOf("x86_64", "x86"))?.name
        )
        // جهاز بلا أصل خاص: universal قبل العام
        assertEquals(
            "hero-vpn-1.10.0-universal-release.apk",
            UpdateChecker.selectAsset(assets, listOf("armeabi-v7a"))?.name
        )
        // بلا universal: الأصل العام بلا وسم معمارية
        assertEquals(
            "hero-vpn-1.10.0-release.apk",
            UpdateChecker.selectAsset(
                assets.filter { !it.name.contains("universal") },
                listOf("armeabi-v7a")
            )?.name
        )
    }

    @Test
    fun `selectAsset accepts arm64 naming used by releases`() {
        // صيغة أسماء إصداراتنا الفعلية: arm64 لا arm64-v8a
        val assets = listOf(
            asset("hero-vpn-1.10.0-release.apk"),
            asset("hero-vpn-1.10.0-arm64-release.apk")
        )
        // أصل arm64 المختصر يجب أن يفوز على الأصل العام مهما كان الترتيب
        assertEquals(
            "hero-vpn-1.10.0-arm64-release.apk",
            UpdateChecker.selectAsset(assets, listOf("arm64-v8a"))?.name
        )
        // وجهاز x86 لا يأخذ أصل x86_64
        assertNull(
            UpdateChecker.selectAsset(
                listOf(asset("hero-vpn-1.10.0-x86_64-release.apk")),
                listOf("x86")
            )
        )
    }

    @Test
    fun `selectAsset rejects debug foreign abi and untrusted urls`() {
        assertNull(
            UpdateChecker.selectAsset(
                listOf(asset("hero-vpn-1.10.0-arm64-v8a-debug.apk")),
                listOf("arm64-v8a")
            )
        )
        assertNull(
            UpdateChecker.selectAsset(
                listOf(asset("hero-vpn-1.10.0-x86_64-release.apk")),
                listOf("arm64-v8a")
            )
        )
        assertNull(
            UpdateChecker.selectAsset(
                listOf(
                    asset(
                        "hero-vpn-1.10.0-arm64-v8a-release.apk",
                        url = "https://evil.example.com/hero.apk"
                    )
                ),
                listOf("arm64-v8a")
            )
        )
        assertNull(
            UpdateChecker.selectAsset(
                listOf(asset("notes.txt"), asset("hero.aab")),
                listOf("arm64-v8a")
            )
        )
        assertNull(UpdateChecker.selectAsset(emptyList(), listOf("arm64-v8a")))
    }

    // ---------------- روابط موثوقة ----------------

    @Test
    fun `trusted github urls only`() {
        assertTrue(
            UpdateChecker.isTrustedGithubUrl(
                "https://github.com/herokarate/hero-vpn/releases/download/x/a.apk"
            )
        )
        assertTrue(
            UpdateChecker.isTrustedGithubUrl(
                "https://api.github.com/repos/herokarate/hero-vpn/releases/latest"
            )
        )
        assertTrue(
            UpdateChecker.isTrustedGithubUrl(
                "https://release-assets.githubusercontent.com/github-production-release-asset/1/a.apk?sig=x"
            )
        )
        assertTrue(
            UpdateChecker.isTrustedGithubUrl(
                "https://objects.githubusercontent.com/a.apk"
            )
        )
        assertFalse(
            UpdateChecker.isTrustedGithubUrl("http://github.com/a.apk")
        )
        assertFalse(
            UpdateChecker.isTrustedGithubUrl("https://evilgithub.com/a.apk")
        )
        assertFalse(
            UpdateChecker.isTrustedGithubUrl("https://github.com.evil.com/a.apk")
        )
        assertFalse(
            UpdateChecker.isTrustedGithubUrl(
                "https://githubusercontent.com.evil.com/a.apk"
            )
        )
        assertFalse(
            UpdateChecker.isTrustedGithubUrl("https://user@github.com/a.apk")
        )
        assertFalse(UpdateChecker.isTrustedGithubUrl(null))
        assertFalse(UpdateChecker.isTrustedGithubUrl(""))
        assertFalse(UpdateChecker.isTrustedGithubUrl("ليس رابطاً"))
    }

    // ---------------- نتيجة الفحص ----------------

    @Test
    fun `evaluate distinguishes update uptodate and current newer`() {
        val release = UpdateChecker.parseReleaseJson(sampleJson)!!
        val abis = listOf("arm64-v8a", "armeabi-v7a")

        val update = UpdateChecker.evaluate(AppVersion(1, 9, 0), release, abis)
        assertTrue(update is CheckOutcome.UpdateAvailable)

        assertTrue(
            UpdateChecker.evaluate(AppVersion(1, 10, 0), release, abis)
                is CheckOutcome.UpToDate
        )

        // حالة أول تثبيت يدوي: الجهاز أحدث من المنشور
        val newer = UpdateChecker.evaluate(AppVersion(1, 11, 0), release, abis)
        assertTrue(newer is CheckOutcome.CurrentNewer)
        newer as CheckOutcome.CurrentNewer
        assertEquals(AppVersion(1, 11, 0), newer.current)
        assertEquals(AppVersion(1, 10, 0), newer.published)
    }

    @Test
    fun `evaluate reports missing suitable asset`() {
        val release = UpdateChecker.parseReleaseJson(sampleJson)!!.copy(
            assets = listOf(asset("hero-vpn-1.10.0-x86_64-release.apk"))
        )
        assertTrue(
            UpdateChecker.evaluate(
                AppVersion(1, 9, 0), release, listOf("arm64-v8a")
            ) is CheckOutcome.NoSuitableAsset
        )
    }

    // ---------------- الجدولة والتأجيل ----------------

    @Test
    fun `auto check at most once per day`() {
        val day = UpdateChecker.AUTO_CHECK_INTERVAL_MS
        assertTrue(UpdateChecker.shouldAutoCheck(true, 0L, 1_000L))
        assertFalse(UpdateChecker.shouldAutoCheck(false, 0L, 1_000L))
        assertFalse(UpdateChecker.shouldAutoCheck(true, 1_000L, 1_000L + day - 1))
        assertTrue(UpdateChecker.shouldAutoCheck(true, 1_000L, 1_000L + day))
        // ساعة رجعت للخلف: لا تعطيل أبدي
        assertTrue(UpdateChecker.shouldAutoCheck(true, 10_000L, 1_000L))
    }

    @Test
    fun `snooze hides same version for a day only`() {
        val now = 1_000_000L
        val until = now + UpdateChecker.SNOOZE_MS
        assertTrue(
            UpdateChecker.isSnoozed(AppVersion(1, 10, 0), "1.10.0", until, now)
        )
        // إصدار أحدث من المؤجَّل يظهر فوراً
        assertFalse(
            UpdateChecker.isSnoozed(AppVersion(1, 11, 0), "1.10.0", until, now)
        )
        // بعد انتهاء التأجيل يظهر
        assertFalse(
            UpdateChecker.isSnoozed(
                AppVersion(1, 10, 0), "1.10.0", until, until + 1
            )
        )
        assertFalse(
            UpdateChecker.isSnoozed(AppVersion(1, 10, 0), null, until, now)
        )
        assertFalse(
            UpdateChecker.isSnoozed(AppVersion(1, 10, 0), "", 0L, now)
        )
    }
}
