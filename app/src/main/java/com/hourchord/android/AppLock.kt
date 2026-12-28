package com.hourchord.android

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.edit

internal val LocalAppLock = staticCompositionLocalOf<AppLock> { error("Missing app lock") }

// The switch is local to this installation. Never save a successful challenge or pending action.
internal class AppLock(private val activity: ComponentActivity) {
    private enum class Action { ENABLE, DISABLE, UNLOCK }
    private val prefs by lazy { activity.getSharedPreferences("device_privacy", Context.MODE_PRIVATE) }
    private val keyguard by lazy { activity.getSystemService(KeyguardManager::class.java) }
    private var pending: Action? = null
    var enabled by mutableStateOf(false)
        private set
    var locked by mutableStateOf(false)
        private set

    private val verify = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val action = pending ?: return@registerForActivityResult
        pending = null
        if (result.resultCode != Activity.RESULT_OK || !keyguard.isDeviceSecure) return@registerForActivityResult
        if (action != Action.UNLOCK) {
            val next = action == Action.ENABLE
            if (!prefs.edit().putBoolean("enabled", next).commit()) {
                prefs.edit { putBoolean("enabled", enabled) }
                message("应用锁设置未保存，请重试")
                return@registerForActivityResult
            }
            enabled = next
            protectWindow()
        }
        locked = false
    }

    fun refresh() {
        val saved = prefs.getBoolean("enabled", false)
        if (saved != enabled) {
            enabled = saved
            locked = saved
        }
        protectWindow()
    }

    private fun protectWindow() {
        if (enabled) activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    fun background() {
        if (enabled && !locked) {
            // Hide the previous frame even when the lifecycle has paused recomposition.
            activity.findViewById<View>(android.R.id.content).alpha = 0f
            locked = true
        }
    }

    private fun message(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    @Suppress("DEPRECATION")
    fun challenge() {
        if (pending != null) return
        val action = when {
            locked -> Action.UNLOCK
            enabled -> Action.DISABLE
            else -> Action.ENABLE
        }
        val reason = when (action) {
            Action.UNLOCK -> "解锁时弦"
            Action.ENABLE -> "开启应用锁"
            Action.DISABLE -> "关闭应用锁"
        }
        val prompt = if (keyguard.isDeviceSecure) keyguard.createConfirmDeviceCredentialIntent(reason, "请验证设备锁屏凭据") else null
        if (prompt == null) {
            message("请先在系统设置中设置锁屏密码、图案或 PIN，再回来验证")
            return
        }
        pending = action
        runCatching { verify.launch(prompt) }.onFailure {
            pending = null
            message("无法打开系统验证，请检查设备锁屏设置")
        }
    }

    @Composable
    fun Gate(content: @Composable () -> Unit) {
        val holder = rememberSaveableStateHolder()
        if (locked) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.safeDrawingPadding().padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center) {
                    Icon(AppIcons.Lock, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(20.dp))
                    Text("时弦已锁定", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(10.dp))
                    Muted("验证设备锁屏凭据后继续")
                    Spacer(Modifier.height(24.dp))
                    PrimaryButton(onClick = ::challenge) { Text("解锁") }
                }
            }
        } else {
            CompositionLocalProvider(LocalAppLock provides this) {
                holder.SaveableStateProvider("workspace", content)
            }
        }
        SideEffect { activity.findViewById<View>(android.R.id.content).alpha = 1f }
    }
}
