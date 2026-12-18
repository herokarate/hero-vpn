package com.auravpn.app.ssh

/**
 * توسيع قالب payload يُرسَل قبل بدء TLS/SSH (بأسلوب تطبيقات النفق الشائعة).
 *
 * الاستبدالات: ‏[host] و[port] و[sni] و[crlf] و[cr] و[lf]
 * (الصيغة التي تقترحها الواجهة في مثال الـ payload).
 * فك الهروب: ‏\r ‏\n ‏\t ‏\\ — أي هروب آخر يبقى حرفياً كما هو.
 *
 * التوسيع بمرور واحد: القيم المستبدَلة لا تُعاد معالجتها، فلا يمكن لقيمة
 * host/sni أن تحقن placeholders أو هروباً جديداً.
 */
object PayloadExpander {

    fun expand(template: String, host: String, port: Int, sni: String): String {
        if (template.isEmpty()) return ""
        val sb = StringBuilder(template.length)
        var i = 0
        while (i < template.length) {
            val c = template[i]
            when {
                c == '\\' && i + 1 < template.length -> {
                    when (template[i + 1]) {
                        'r' -> { sb.append('\r'); i += 2 }
                        'n' -> { sb.append('\n'); i += 2 }
                        't' -> { sb.append('\t'); i += 2 }
                        '\\' -> { sb.append('\\'); i += 2 }
                        else -> { sb.append(c); i++ }
                    }
                }
                c == '[' -> {
                    when {
                        template.startsWith("[host]", i) -> { sb.append(host); i += 6 }
                        template.startsWith("[port]", i) -> { sb.append(port); i += 6 }
                        template.startsWith("[sni]", i) -> { sb.append(sni); i += 5 }
                        template.startsWith("[crlf]", i) -> { sb.append("\r\n"); i += 6 }
                        template.startsWith("[cr]", i) -> { sb.append('\r'); i += 4 }
                        template.startsWith("[lf]", i) -> { sb.append('\n'); i += 4 }
                        else -> { sb.append(c); i++ }
                    }
                }
                else -> { sb.append(c); i++ }
            }
        }
        return sb.toString()
    }
}
