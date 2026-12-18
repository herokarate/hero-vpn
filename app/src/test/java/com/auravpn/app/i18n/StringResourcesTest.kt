package com.auravpn.app.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * يتحقق من تطابق مفاتيح موارد النصوص بين اللغات الثماني:
 * values (عربي، المرجع) و values-en/fr/es/tr/fa/ur/ru.
 * يقرأ ملفات strings.xml مباشرة من مسار المشروع، دون الحاجة لموارد Android.
 */
class StringResourcesTest {

    private val locales = listOf(
        "values", "values-en", "values-fr", "values-es",
        "values-tr", "values-fa", "values-ur", "values-ru",
    )

    private fun resDir(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            for (candidate in listOf(
                File(dir, "app/src/main/res"),
                File(dir, "src/main/res"),
            )) {
                if (File(candidate, "values/strings.xml").isFile) return candidate
            }
            dir = dir.parentFile
        }
        fail("لم يُعثر على app/src/main/res انطلاقاً من ${System.getProperty("user.dir")}")
        error("unreachable")
    }

    /** اسم المفتاح -> النص، مع كشف التكرار. */
    private fun stringsOf(locale: String): Map<String, String> {
        val file = File(resDir(), "$locale/strings.xml")
        assertTrue("ملف مفقود: ${file.path}", file.isFile)
        val doc = DocumentBuilderFactory.newInstance()
            .newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val result = LinkedHashMap<String, String>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as Element
            val name = element.getAttribute("name")
            assertTrue("مفتاح مكرر في $locale: $name", name !in result)
            result[name] = element.textContent
        }
        assertTrue("لا مفاتيح في $locale", result.isNotEmpty())
        return result
    }

    private fun placeholders(text: String): List<String> =
        // علامة النسبة العربية ٪ في النص العربي تقابل %% في بقية اللغات
        Regex("%(\\d+)\\\$s|%%").findAll(text.replace("٪", "%%"))
            .map { it.value }.sorted().toList()

    @Test
    fun allLocalesHaveSameKeysAsArabic() {
        val reference = stringsOf("values").keys
        for (locale in locales.drop(1)) {
            val keys = stringsOf(locale).keys
            assertEquals(
                "مفاتيح ناقصة في $locale: ${reference - keys}؛ زائدة: ${keys - reference}",
                reference, keys,
            )
        }
    }

    @Test
    fun placeholdersMatchArabicInEveryLocale() {
        val reference = stringsOf("values")
        for (locale in locales.drop(1)) {
            for ((key, text) in stringsOf(locale)) {
                assertEquals(
                    "متغيرات $key في $locale لا تطابق العربية",
                    placeholders(reference.getValue(key)), placeholders(text),
                )
            }
        }
    }

    @Test
    fun keysAreValidResourceNamesAndValuesNonEmpty() {
        val validName = Regex("[a-z][a-z0-9_]*")
        for (locale in locales) {
            for ((key, text) in stringsOf(locale)) {
                assertTrue("اسم مفتاح غير صالح في $locale: $key", validName.matches(key))
                assertTrue("قيمة فارغة في $locale: $key", text.isNotEmpty())
            }
        }
    }
}
