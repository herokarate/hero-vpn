package com.auravpn.app.ui

import android.app.Activity
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.auravpn.app.data.AppLockStore
import com.auravpn.app.data.PinThrottle

/**
 * شاشة قفل التطبيق: بصمة النظام إن توفرت (API 28+) مع PIN بديلاً
 * دائماً. أجهزة بلا بصمة تستخدم PIN فقط برسالة واضحة.
 * القفل للواجهة فقط: النفق والإشعار والبلاطة يعملون أثناءه.
 */
@Composable
fun AppLockScreen(onUnlocked: () -> Unit) {
    val context = LocalContext.current
    val store = remember { AppLockStore(context) }
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val biometricAvailable = remember { isBiometricAvailable(context) }

    fun tryBiometric() {
        val activity = context as? Activity ?: return
        if (Build.VERSION.SDK_INT < 28) return
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle(L10n.t("فتح Hero VPN"))
            .setSubtitle(L10n.t("استخدم بصمتك أو PIN"))
            .setNegativeButton(L10n.t("استخدام PIN"), activity.mainExecutor) { _, _ -> }
            .build()
        prompt.authenticate(
            CancellationSignal(),
            activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult?
                ) {
                    onUnlocked()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    if (errorCode != 13 /* ERROR_NEGATIVE_BUTTON */ &&
                        errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED
                    ) {
                        error = L10n.t("تعذر التحقق بالبصمة. أدخل PIN.")
                    }
                }
            }
        )
    }

    LaunchedEffect(Unit) {
        if (biometricAvailable) tryBiometric()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            Icons.Rounded.Lock,
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(16.dp))
        Text(L10n.t("Hero VPN مقفل"), style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text(
            if (biometricAvailable) {
                L10n.t("افتح بالبصمة أو أدخل PIN.")
            } else {
                L10n.t("البصمة غير متاحة على هذا الجهاز. أدخل PIN.")
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(
            value = pin,
            onValueChange = { pin = it.filter { c -> c.isDigit() }.take(8) },
            label = { Text("PIN") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        error?.let {
            Spacer(Modifier.height(10.dp))
            Text(it, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = {
                val state = store.attemptState()
                val remaining = PinThrottle.remainingLockMs(
                    state, System.currentTimeMillis()
                )
                when {
                    remaining > 0L -> error =
                        L10n.t("محاولات كثيرة. انتظر ${remaining / 1000 + 1} ثانية وحاول تاني.")
                    store.attemptUnlock(pin) -> onUnlocked()
                    else -> {
                        error = L10n.t("PIN غير صحيح.")
                        pin = ""
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text(L10n.t("فتح")) }
        if (biometricAvailable) {
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = { tryBiometric() },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.Fingerprint, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(L10n.t("الفتح بالبصمة"))
            }
        }
    }
}

private fun isBiometricAvailable(context: android.content.Context): Boolean {
    if (Build.VERSION.SDK_INT < 28) return false
    val manager = context.getSystemService(BiometricManager::class.java) ?: return false
    return if (Build.VERSION.SDK_INT >= 30) {
        manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) ==
            BiometricManager.BIOMETRIC_SUCCESS
    } else {
        @Suppress("DEPRECATION")
        manager.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
    }
}
