package com.hourchord.android

import android.content.Context
import android.os.Build
import android.os.Process
import java.io.File
import java.util.zip.ZipFile

internal data class LocalInferRuntimeStatus(
    val isArm64: Boolean,
    val primaryAbi: String,
    val nativeBridgePackaged: Boolean,
    val pinnedModelReady: Boolean,
    val pinnedModelDisplayName: String,
)

internal fun isArm64Device(): Boolean =
    Process.is64Bit() && Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "arm64-v8a"

internal fun isInferBridgePackaged(context: Context): Boolean {
    if (!isArm64Device()) return false
    val info = context.applicationInfo ?: return false
    val nativeDir = info.nativeLibraryDir
    if (!nativeDir.isNullOrEmpty() && File(nativeDir, "libhourchord_llama.so").isFile) return true
    val apkPath = info.sourceDir
    if (apkPath.isNullOrEmpty()) return false
    return runCatching {
        ZipFile(apkPath).use { zip -> zip.getEntry("lib/arm64-v8a/libhourchord_llama.so") != null }
    }.getOrDefault(false)
}

// 仅供主进程 UI 只读检查，严禁在主进程调用 System.loadLibrary。
internal fun inspectLocalInferRuntimeStatus(context: Context): LocalInferRuntimeStatus {
    val candidate = PINNED_PHASE0_LOCAL_CANDIDATES.first()
    val bridgePresent = isInferBridgePackaged(context)
    val modelReady = runCatching {
        LocalModelStore(File(context.filesDir, INFER_MODELS_DIR_NAME)).findVerifiedPinnedCandidate(candidate) != null
    }.getOrDefault(false)
    val abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty().ifEmpty { "unknown" }
    return LocalInferRuntimeStatus(
        isArm64 = isArm64Device(),
        primaryAbi = abi,
        nativeBridgePackaged = bridgePresent,
        pinnedModelReady = modelReady,
        pinnedModelDisplayName = candidate.displayName,
    )
}

// 仅在独立 `:infer` 进程的 LocalInferenceService 中按需调用。
internal fun createInferBackend(context: Context): LocalInferBackend? {
    if (!isArm64Device()) return null
    return try {
        System.loadLibrary("hourchord_llama")
        NativeLocalInferBackend(context.applicationContext)
    } catch (_: LinkageError) {
        null
    }
}
