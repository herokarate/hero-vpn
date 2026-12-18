package com.auravpn.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.auravpn.app.data.FeedbackEvent
import com.auravpn.app.vpn.Feedback
import com.auravpn.app.vpn.LinkState
import com.auravpn.app.vpn.ProfileConnectState
import java.util.Locale
import kotlin.math.max

data class SpeedReading(val value: String, val unit: String)

fun formatSpeed(bytesPerSecond: Long): SpeedReading {
    val kb = bytesPerSecond / 1024.0
    return when {
        kb < 1000.0 -> SpeedReading(String.format(Locale.US, "%.0f", kb), "KB/s")
        else -> SpeedReading(String.format(Locale.US, "%.1f", kb / 1024.0), "MB/s")
    }
}

fun formatDuration(millis: Long): String {
    val total = millis / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%02d:%02d", m, s)
}

fun formatBytes(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb < 1024.0) String.format(Locale.US, "%.1f MB", mb)
    else String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

/** بطاقة Material 3 المشتركة: سطح ملوّن، حافة 28dp، بلا حدود. */
@Composable
fun HeroCard(
    modifier: Modifier = Modifier,
    borderColor: Color? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val hero = LocalHeroColors.current
    // بطاقة Material 3 ملوّنة (tonal) بلا حدود، تتكيف مع Material You
    val colors = CardDefaults.cardColors(containerColor = hero.surface)
    val shape = RoundedCornerShape(28.dp)
    if (onClick != null) {
        Card(onClick = onClick, modifier = modifier, shape = shape, colors = colors) {
            Column(modifier = Modifier.padding(contentPadding), content = content)
        }
    } else {
        Card(modifier = modifier, shape = shape, colors = colors) {
            Column(modifier = Modifier.padding(contentPadding), content = content)
        }
    }
}

/** توضيح أن SNI لا ينطبق على وضع بلا مصافحة TLS باسم مضيف. */
@Composable
fun SniNotApplicableNote(modeLabel: String) {
    val hero = LocalHeroColors.current
    Text(
        text = L10n.t("المضيف SNI لا ينطبق على $modeLabel: لا توجد مصافحة TLS باسم مضيف في هذا الوضع، فلا يوجد حقل SNI هنا. SNI موجود في TLS/SSH وXray. بديل التمويه هنا هو اختيار بروتوكول/منفذ آخر إن وُجد (مثل TCP 443 في OpenVPN)."),
        style = MaterialTheme.typography.bodySmall,
        color = hero.textLo
    )
}

/** رسالة حالة/خطأ موحدة: تظليل خفيف بلون الحالة وحد بنفس اللون. */
@Composable
fun HeroBanner(
    text: String,
    isError: Boolean = false,
    modifier: Modifier = Modifier
) {
    val hero = LocalHeroColors.current
    val color = if (isError) hero.danger else hero.connected
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        textAlign = TextAlign.Center,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 14.dp, vertical = 10.dp)
    )
}

/**
 * زر اتصال/فصل بطاقة بروفايل في «بروفايلاتي» — الشكل رقم 1
 * الذي اختاره أحمد من المعاينة: «دائرة الطاقة وحلقة الحالة».
 * دائرة بأيقونة طاقة وحلقة حالة (سماوية منفصل، قوس ذهبي
 * دوّار وقت الاتصال، دائرة خضراء ممتلئة بهالة عند الاتصال).
 * الألوان من هوية Hero (تتكيف مع Material You والأسود النقي).
 *
 * الكارت المدمج (طلب أحمد: الكارت أصغر بوضوح) يوزّع العناصر
 * على صفين بارتفاع 48dp لكل صف: دائرة الطاقة بجانب الاسم في
 * الصف الأول، ونص الحالة بجانب أزرار التعديل/المشاركة/الحذف
 * في الصف الثاني، بدل صف اسم ضيق ثم صف اتصال كامل بارتفاع
 * 64dp. لذلك الدائرة ونص الحالة مكوّنان منفصلان هنا،
 * و[ProfileConnectButton] يجمعهما لمن يحتاجهما في صف واحد.
 */
private fun profileConnectTitle(state: ProfileConnectState): String =
    when (state) {
        ProfileConnectState.CONNECTED -> L10n.t("متصل")
        ProfileConnectState.CONNECTING -> L10n.t("جاري الاتصال…")
        ProfileConnectState.DISCONNECTED -> L10n.t("اتصال")
    }

private fun profileConnectSubtitle(state: ProfileConnectState): String =
    when (state) {
        ProfileConnectState.CONNECTED -> L10n.t("النفق شغال، اضغط للفصل")
        ProfileConnectState.CONNECTING -> L10n.t("بنوصل بالسيرفر، لحظة")
        ProfileConnectState.DISCONNECTED -> L10n.t("جاهز للاتصال")
    }

private fun profileConnectA11y(state: ProfileConnectState): String =
    when (state) {
        ProfileConnectState.CONNECTED -> L10n.t("متصل — اضغط للفصل")
        ProfileConnectState.CONNECTING -> L10n.t("جاري الاتصال — اضغط للإلغاء")
        ProfileConnectState.DISCONNECTED -> L10n.t("اتصال بهذا البروفايل")
    }

/**
 * دائرة الطاقة وحدها: منطقة ضغط 48dp، دائرة مرئية 40dp
 * (هالة 48dp عند الاتصال). شارة صح صغيرة عند اختيار
 * البروفايل حتى لا تضيع علامة الاختيار بعد إزالة شريحة
 * الأيقونة القديمة من الكارت. الحالة معلنة لقارئ الشاشة
 * وصفاً وحالةً.
 */
@Composable
fun ProfilePowerButton(
    state: ProfileConnectState,
    selected: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hero = LocalHeroColors.current
    val context = LocalContext.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(48.dp)
            .clip(CircleShape)
            .semantics {
                role = Role.Button
                contentDescription = profileConnectA11y(state)
                stateDescription = profileConnectTitle(state)
            }
            .clickable {
                Feedback.emit(context, FeedbackEvent.TAP)
                onClick()
            }
    ) {
        if (state == ProfileConnectState.CONNECTING) {
            val transition = rememberInfiniteTransition(label = "profileRing")
            val spin by transition.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(
                    animation = tween(
                        durationMillis = 1200,
                        easing = LinearEasing
                    ),
                    repeatMode = RepeatMode.Restart
                ),
                label = "profileRingSpin"
            )
            Canvas(Modifier.size(44.dp)) {
                val ringR = size.minDimension / 2f - 2.dp.toPx()
                drawCircle(
                    color = hero.gold.copy(alpha = 0.22f),
                    radius = ringR,
                    style = Stroke(width = 3.dp.toPx())
                )
                drawArc(
                    color = hero.gold,
                    startAngle = spin,
                    sweepAngle = 115f,
                    useCenter = false,
                    topLeft = Offset(
                        center.x - ringR, center.y - ringR
                    ),
                    size = Size(ringR * 2f, ringR * 2f),
                    style = Stroke(
                        width = 3.5.dp.toPx(), cap = StrokeCap.Round
                    )
                )
            }
        } else if (state == ProfileConnectState.CONNECTED) {
            // هالة خضراء حول الدائرة الممتلئة
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(hero.connected.copy(alpha = 0.18f))
            )
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(hero.connected)
                    .border(
                        2.dp,
                        hero.connected.copy(alpha = 0.65f),
                        CircleShape
                    )
            )
        } else {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(hero.primary.copy(alpha = 0.10f))
                    .border(2.dp, hero.primary, CircleShape)
            )
        }
        Icon(
            imageVector = Icons.Rounded.PowerSettingsNew,
            contentDescription = null,
            tint = when (state) {
                ProfileConnectState.CONNECTED ->
                    if (hero.isDark) Color(0xFF03263D) else Color.White
                ProfileConnectState.CONNECTING -> hero.gold
                ProfileConnectState.DISCONNECTED -> hero.primary
            },
            modifier = Modifier.size(22.dp)
        )
        if (selected) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(hero.primary)
                    .border(1.5.dp, hero.surface, CircleShape)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = hero.onPrimary,
                    modifier = Modifier.size(10.dp)
                )
            }
        }
    }
}

/**
 * نص حالة الاتصال بجانب أزرار الكارت: عنوان الحالة وشرح
 * صغير، قابل للضغط لنفس فعل الدائرة (منطقة ضغط بارتفاع
 * 48dp على الأقل) لكن بلا عقدة دلالية مكررة لقارئ الشاشة؛
 * الدائرة هي زر الاتصال المعلن.
 */
@Composable
fun ProfileConnectStatus(
    state: ProfileConnectState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hero = LocalHeroColors.current
    val accent = when (state) {
        ProfileConnectState.CONNECTED -> hero.connected
        ProfileConnectState.CONNECTING -> hero.gold
        ProfileConnectState.DISCONNECTED -> hero.primary
    }
    Column(
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clearAndSetSemantics { }
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp)
    ) {
        Text(
            text = profileConnectTitle(state),
            style = MaterialTheme.typography.titleSmall,
            color = accent,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = profileConnectSubtitle(state),
            style = MaterialTheme.typography.labelSmall,
            color = hero.textLo,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** الدائرة ونص الحالة في صف واحد مدمج بارتفاع 48dp. */
@Composable
fun ProfileConnectButton(
    state: ProfileConnectState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
    ) {
        ProfilePowerButton(state = state, onClick = onClick)
        Spacer(Modifier.width(6.dp))
        ProfileConnectStatus(
            state = state,
            onClick = onClick,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
fun Sparkline(samples: List<Float>, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        if (samples.size < 2) return@Canvas
        val peak = max(samples.maxOrNull() ?: 1f, 1f)
        val stepX = size.width / (samples.size - 1).toFloat()
        val points = samples.mapIndexed { index, value ->
            Offset(
                x = index * stepX,
                y = size.height - (value / peak) * size.height * 0.82f - 2f
            )
        }
        val line = Path().apply {
            points.forEachIndexed { index, point ->
                if (index == 0) moveTo(point.x, point.y) else lineTo(point.x, point.y)
            }
        }
        val area = Path().apply {
            addPath(line)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(
            path = area,
            brush = Brush.verticalGradient(
                listOf(color.copy(alpha = 0.28f), color.copy(alpha = 0f))
            )
        )
        drawPath(
            path = line,
            color = color,
            style = Stroke(
                width = 2.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
        drawCircle(color = color, radius = 2.6.dp.toPx(), center = points.last())
    }
}

@Composable
fun SpeedCard(
    label: String,
    reading: SpeedReading,
    samples: List<Float>,
    color: Color,
    icon: ImageVector,
    modifier: Modifier = Modifier
) {
    val hero = LocalHeroColors.current
    HeroCard(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(color.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(15.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, color = hero.textLo)
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = reading.value,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = hero.textHi
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = reading.unit,
                fontSize = 11.sp,
                color = hero.textLo,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }
        Spacer(Modifier.height(6.dp))
        Sparkline(
            samples = samples,
            color = color,
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
        )
    }
}

@Composable
fun PingChip(pingMs: Int) {
    val hero = LocalHeroColors.current
    val color = when {
        pingMs <= 0 -> hero.textLo
        pingMs < 60 -> hero.connected
        pingMs < 120 -> hero.gold
        else -> hero.danger
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.30f), RoundedCornerShape(50))
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = if (pingMs > 0) "$pingMs ms" else "—",
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1
        )
    }
}

/**
 * زر الاتصال الدائري المركزي:
 * منفصل هادئ (سطح + حلقة سماوية)، جارٍ الاتصال (حلقة ذهبية دوّارة + نبض)،
 * متصل (تدرج سماوي/أخضر + توهج متمدد)، خطأ (أحمر ناعم).
 */
@Composable
fun ConnectOrb(state: LinkState, awaitingHandshake: Boolean = false, onClick: () -> Unit) {
    val hero = LocalHeroColors.current
    val active = state == LinkState.UP && !awaitingHandshake
    val connecting = state == LinkState.CONNECTING || awaitingHandshake
    val error = state == LinkState.ERROR

    val transition = rememberInfiniteTransition(label = "orb")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse"
    )
    val spin by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "spin"
    )
    val breathing by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1700, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breathing"
    )

    val ringColor by animateColorAsState(
        targetValue = when {
            active -> hero.connected
            connecting -> hero.gold
            error -> hero.danger
            else -> hero.primary
        },
        animationSpec = tween(durationMillis = 450),
        label = "orbRing"
    )
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val orbScale by animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = tween(durationMillis = 140),
        label = "orbScale"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(264.dp)
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val center = this.center
            val baseR = size.minDimension / 2f * 0.64f

            // حلقتا إرشاد ثابتتان خفيفتان
            drawCircle(
                color = hero.line.copy(alpha = 0.55f),
                radius = baseR * 1.46f,
                center = center,
                style = Stroke(width = 1.dp.toPx())
            )
            drawCircle(
                color = hero.line.copy(alpha = 0.35f),
                radius = baseR * 1.24f,
                center = center,
                style = Stroke(width = 1.dp.toPx())
            )

            when {
                active -> repeat(3) { i ->
                    val progress = ((pulse + i / 3f) % 1f)
                    drawCircle(
                        color = hero.connected.copy(alpha = (1f - progress) * 0.30f),
                        radius = baseR * (1f + progress * 0.46f),
                        center = center,
                        style = Stroke(width = 1.6.dp.toPx())
                    )
                }
                connecting -> {
                    // هالة نابضة + قوس دوّار حول الزر
                    drawCircle(
                        color = hero.gold.copy(alpha = breathing * 0.16f),
                        radius = baseR * 1.14f,
                        center = center
                    )
                    val arcR = baseR * 1.13f
                    drawArc(
                        color = hero.gold,
                        startAngle = spin,
                        sweepAngle = 110f,
                        useCenter = false,
                        topLeft = Offset(center.x - arcR, center.y - arcR),
                        size = Size(arcR * 2f, arcR * 2f),
                        style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
                    )
                    drawArc(
                        color = hero.primary.copy(alpha = 0.55f),
                        startAngle = spin + 180f,
                        sweepAngle = 70f,
                        useCenter = false,
                        topLeft = Offset(center.x - arcR, center.y - arcR),
                        size = Size(arcR * 2f, arcR * 2f),
                        style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
                else -> drawCircle(
                    color = ringColor.copy(alpha = breathing * 0.10f),
                    radius = baseR * 1.12f,
                    center = center
                )
            }
        }

        val orbBrush = when {
            active -> Brush.radialGradient(
                listOf(
                    hero.connected.copy(alpha = breathing),
                    hero.primary.copy(alpha = 0.55f),
                    hero.surfaceHi
                )
            )
            connecting -> Brush.radialGradient(
                listOf(hero.surfaceHi, hero.surface)
            )
            error -> Brush.radialGradient(
                listOf(hero.danger.copy(alpha = 0.22f), hero.surface)
            )
            else -> Brush.radialGradient(
                listOf(hero.surfaceHi, hero.surface)
            )
        }
        val contentColor = when {
            active -> if (hero.isDark) Color(0xFF03263D) else Color.White
            connecting -> hero.gold
            error -> hero.danger
            else -> hero.primary
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(184.dp)
                .graphicsLayer {
                    scaleX = orbScale
                    scaleY = orbScale
                }
                .clip(CircleShape)
                .background(brush = orbBrush)
                .border(
                    width = 1.5.dp,
                    color = ringColor.copy(alpha = if (active || connecting) 0.85f else 0.45f),
                    shape = CircleShape
                )
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onClick
                )
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = if (connecting) Icons.Rounded.Autorenew
                    else Icons.Rounded.PowerSettingsNew,
                    contentDescription = if (state == LinkState.UP) L10n.t("قطع الاتصال") else L10n.t("اتصال"),
                    tint = contentColor,
                    modifier = Modifier
                        .size(48.dp)
                        .graphicsLayer { if (connecting) rotationZ = spin }
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = when {
                        active -> L10n.t("قطع الاتصال")
                        connecting -> L10n.t("جارٍ الاتصال…")
                        error -> L10n.t("حاول تاني")
                        else -> L10n.t("اتصال")
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
fun StatusPill(text: String, color: Color, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1
        )
    }
}


/** تأكيد حذف بروفايل: ضغطة خاطئة في الكروت المضغوطة لا تمسح بيانات نهائياً. */
@Composable
fun DeleteProfileDialog(
    profileName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val hero = LocalHeroColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = hero.surface,
        shape = RoundedCornerShape(28.dp),
        title = { Text(L10n.t("حذف البروفايل"), color = hero.textHi) },
        text = {
            Text(
                L10n.t("هيتحذف بروفايل $profileName ببياناته، وتقدر تتراجع لمدة 8 ثواني بعد الحذف. متأكد؟"),
                color = hero.textLo,
                style = MaterialTheme.typography.bodyMedium
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = hero.danger,
                    contentColor = hero.onPrimary
                )
            ) { Text(L10n.t("حذف")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(L10n.t("إلغاء"), color = hero.textLo)
            }
        }
    )
}

/**
 * قائمة بروفايلات أدائية (اقتراح 4): القوائم القصيرة كما كانت
 * تماماً (Column داخل تمرير الصفحة)، والطويلة (> [LAZY_THRESHOLD])
 * LazyColumn بارتفاع أقصى ومفاتيح ثابتة فلا تُركَّب إلا البطاقات
 * الظاهرة — اشتراكات بمئات البروفايلات كانت تُركّب كلها دفعة واحدة
 * داخل verticalScroll. محتوى البطاقة نفسه بلا أي تغيير وظيفي.
 * صف الاسترجاع الاختياري يُدرج في موضعه داخل القائمة نفسها
 * بمفتاح ثابت، فلا يقفز التمرير ولا يظهر بعيداً عن مكان الحذف.
 */
@Composable
fun <T> LazyProfileList(
    items: List<T>,
    key: (T) -> Any,
    undoIndex: Int? = null,
    undoContent: @Composable () -> Unit = {},
    content: @Composable (T) -> Unit
) {
    val insertion = undoIndex?.coerceIn(0, items.size)
    val rowCount = items.size + if (insertion == null) 0 else 1
    if (rowCount <= LAZY_THRESHOLD) {
        Column(modifier = Modifier.fillMaxWidth()) {
            items.forEachIndexed { index, item ->
                if (index == insertion) undoContent()
                content(item)
            }
            if (insertion == items.size) undoContent()
        }
    } else {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
        ) {
            items(
                count = rowCount,
                key = { position ->
                    if (position == insertion) {
                        INLINE_UNDO_ROW_KEY
                    } else {
                        val itemIndex = if (
                            insertion != null && position > insertion
                        ) position - 1 else position
                        "profile:" + key(items[itemIndex])
                    }
                }
            ) { position ->
                if (position == insertion) {
                    undoContent()
                } else {
                    val itemIndex = if (
                        insertion != null && position > insertion
                    ) position - 1 else position
                    content(items[itemIndex])
                }
            }
        }
    }
}

private const val LAZY_THRESHOLD = 12
