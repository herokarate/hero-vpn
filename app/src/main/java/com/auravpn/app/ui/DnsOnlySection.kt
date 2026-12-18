package com.auravpn.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.auravpn.app.data.DnsProvider
import com.auravpn.app.data.effectiveDnsServers
import com.auravpn.app.data.isValidIpv4
import com.auravpn.app.dns.DnsOnlyPhase
import com.auravpn.app.dns.DnsOnlyServers
import com.auravpn.app.dns.DnsOnlyState

/**
 * قسم وضع «DNS فقط»: اختيار خادم DNS (حجب إعلانات/Google/…) يعمل
 * وحده من غير VPN ومن غير تغيير IP أو الدولة. التشغيل/الإيقاف من
 * الزر الكبير في الشاشة الرئيسية، وتبديل الخادم أثناء العمل يُعاد
 * تطبيقه فوراً عبر الـ ViewModel.
 */
@Composable
fun DnsOnlySection(
    provider: DnsProvider,
    customPrimary: String,
    customSecondary: String,
    onProviderChange: (DnsProvider) -> Unit,
    onCustomDnsChange: (String, String) -> Unit
) {
    val hero = LocalHeroColors.current
    val phase = DnsOnlyState.phase
    var primary by remember(customPrimary) { mutableStateOf(customPrimary) }
    var secondary by remember(customSecondary) { mutableStateOf(customSecondary) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HeroCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = L10n.t("DNS فقط — من غير VPN"),
                style = MaterialTheme.typography.titleMedium,
                color = hero.textHi,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = L10n.t("يغيّر خادم DNS الذي تستخدمه شبكتك فقط، مثلاً لحجب الإعلانات، ") +
                    L10n.t("من غير أي سيرفر VPN: عنوان IP ودولتك لا يتغيران، ") +
                    L10n.t("وهذا الوضع لا يخفي هويتك ولا يشفّر ترافيكك كله."),
                style = MaterialTheme.typography.bodySmall,
                color = hero.textLo
            )
            Spacer(Modifier.height(6.dp))
            SniNotApplicableNote("DNS")
            Spacer(Modifier.height(6.dp))
            Text(
                text = when (phase) {
                    DnsOnlyPhase.CONNECTED ->
                        L10n.t("يعمل الآن — الخوادم: ") +
                            DnsOnlyState.servers.joinToString(", ")
                    DnsOnlyPhase.STARTING -> L10n.t("جاري التشغيل وفحص خادم DNS…")
                    DnsOnlyPhase.ERROR -> L10n.t("توقف بسبب خطأ — راجع السجل أسفل")
                    DnsOnlyPhase.IDLE ->
                        L10n.t("متوقف — اختر الخادم ثم اضغط زر التشغيل الكبير")
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (phase == DnsOnlyPhase.CONNECTED) {
                    hero.connected
                } else {
                    hero.gold
                },
                fontWeight = FontWeight.Medium
            )
        }

        HeroCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = L10n.t("خادم DNS"),
                style = MaterialTheme.typography.titleMedium,
                color = hero.textHi,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(8.dp))
            DnsOnlyServers.providers.forEach { option ->
                val selected = provider == option
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(
                            if (selected) hero.primary.copy(alpha = 0.10f)
                            else hero.surface
                        )
                        .border(
                            1.dp,
                            if (selected) hero.primary.copy(alpha = 0.55f)
                            else hero.line,
                            RoundedCornerShape(16.dp)
                        )
                        .clickable { onProviderChange(option) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = selected,
                        onClick = { onProviderChange(option) }
                    )
                    Spacer(Modifier.width(6.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = dnsProviderLabel(option),
                            style = MaterialTheme.typography.titleSmall,
                            color = hero.textHi
                        )
                        Text(
                            text = dnsProviderDescription(option),
                            style = MaterialTheme.typography.bodySmall,
                            color = hero.textLo
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            if (provider == DnsProvider.CUSTOM) {
                val primaryInvalid = primary.isNotBlank() &&
                    !isValidIpv4(primary.trim())
                val secondaryInvalid = secondary.isNotBlank() &&
                    !isValidIpv4(secondary.trim())
                OutlinedTextField(
                    value = primary,
                    onValueChange = {
                        primary = it
                        onCustomDnsChange(it, secondary)
                    },
                    label = { Text(L10n.t("DNS أساسي (IPv4)")) },
                    placeholder = { Text("8.8.8.8") },
                    singleLine = true,
                    isError = primaryInvalid,
                    supportingText = if (primaryInvalid) {
                        {
                            Text(
                                L10n.t("عنوان IPv4 غير صالح — لن يُستخدم حتى يُصحَّح.")
                            )
                        }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = secondary,
                    onValueChange = {
                        secondary = it
                        onCustomDnsChange(primary, it)
                    },
                    label = { Text(L10n.t("DNS ثانوي (اختياري)")) },
                    placeholder = { Text("8.8.4.4") },
                    singleLine = true,
                    isError = secondaryInvalid,
                    supportingText = if (secondaryInvalid) {
                        {
                            Text(
                                L10n.t("عنوان IPv4 غير صالح — لن يُستخدم حتى يُصحَّح.")
                            )
                        }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        if (DnsOnlyState.queries > 0L || phase == DnsOnlyPhase.CONNECTED) {
            HeroCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = L10n.t("إحصائيات DNS"),
                    style = MaterialTheme.typography.titleMedium,
                    color = hero.textHi,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    DnsStat(L10n.t("طلبات"), DnsOnlyState.queries)
                    DnsStat(L10n.t("ردود"), DnsOnlyState.answered)
                    DnsStat(L10n.t("محجوب"), DnsOnlyState.blocked)
                    DnsStat(L10n.t("فشل"), DnsOnlyState.failed)
                }
            }
        }

        HeroCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = L10n.t("حدود هذا الوضع"),
                style = MaterialTheme.typography.titleMedium,
                color = hero.textHi,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = L10n.t("حجب الإعلانات يعمل على مستوى النطاقات فقط، فلا يحجب كل إعلان. ") +
                    L10n.t("وبعض التطبيقات والمتصفحات تستخدم DNS مشفراً خاصاً بها ") +
                    L10n.t("(DNS over HTTPS) أو إعداد «DNS الخاص» في أندرويد، فلا تتأثر بهذا الوضع. ") +
                    L10n.t("وتشغيله يوقف أي وضع VPN آخر، والعكس صحيح، لأن أندرويد يسمح بنفق واحد."),
                style = MaterialTheme.typography.bodySmall,
                color = hero.textLo
            )
        }

        val log = DnsOnlyState.logLines
        if (log.isNotEmpty()) {
            HeroCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = L10n.t("سجل DNS"),
                    style = MaterialTheme.typography.titleMedium,
                    color = hero.textHi,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(6.dp))
                log.takeLast(12).forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = hero.textLo
                    )
                }
            }
        }
    }
}

@Composable
private fun DnsStat(label: String, value: Long) {
    val hero = LocalHeroColors.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = hero.textLo
        )
        Text(
            text = value.toString(),
            style = MaterialTheme.typography.titleMedium,
            color = hero.textHi,
            fontWeight = FontWeight.Bold
        )
    }
}

private fun dnsProviderLabel(provider: DnsProvider): String = when (provider) {
    DnsProvider.ADGUARD -> "AdGuard — " + L10n.t("حجب إعلانات")
    DnsProvider.GOOGLE -> "Google"
    DnsProvider.CLOUDFLARE -> "Cloudflare"
    DnsProvider.QUAD9 -> "Quad9"
    DnsProvider.CUSTOM -> L10n.t("مخصص")
    DnsProvider.PROFILE -> "AdGuard"
}

private fun dnsProviderDescription(provider: DnsProvider): String {
    val servers = effectiveDnsServers(provider, "", "").joinToString(", ")
    return when (provider) {
        DnsProvider.ADGUARD ->
            L10n.t("يحجب نطاقات الإعلانات والتتبع المعروفة") + " · $servers"
        DnsProvider.GOOGLE -> L10n.t("DNS جوجل العام") + " · $servers"
        DnsProvider.CLOUDFLARE -> L10n.t("سريع ويركّز على الخصوصية") + " · $servers"
        DnsProvider.QUAD9 -> L10n.t("يحجب النطاقات الخبيثة المعروفة") + " · $servers"
        DnsProvider.CUSTOM -> L10n.t("عنوان IPv4 من اختيارك")
        DnsProvider.PROFILE -> servers
    }
}
