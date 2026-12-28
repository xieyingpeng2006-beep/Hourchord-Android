package com.hourchord.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageDecoder
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 一步到位 CameraX + ZXing 离线加密二维码导入弹窗（第 7.7.1 节通道 3）：
 * - 实时相机识别桌面端 `hc-music://v1/...` 加密转移二维码（无 GMS 依赖）；
 * - 拒权或无摄像头时同页无缝降级「从相册选二维码」或「粘贴加密转移码」；
 * - 识别后输入桌面端 6 位一次性数字确认码，在本地 PBKDF2+AES-256-GCM 离线解密导入（强制 5 分钟 TTL）。
 */
@Composable
internal fun MusicQrScannerDialog(
    onImportedBundle: (MusicTransferBundle) -> Unit,
    onDismiss: () -> Unit,
    cameraLocallyDisabled: Boolean = false,
    onReEnableCameraPermission: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme

    val hasCameraHardware = remember {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    }
    var localCameraDisabled by remember(cameraLocallyDisabled) { mutableStateOf(cameraLocallyDisabled) }
    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
                !cameraLocallyDisabled,
        )
    }
    var showPermModal by remember { mutableStateOf(hasCameraHardware && !hasCameraPerm) }
    var permDeniedOnce by rememberSaveable { mutableStateOf(false) }

    var scannedUri by remember { mutableStateOf("") }
    var manualPasteMode by rememberSaveable { mutableStateOf(!hasCameraHardware) }
    var pinInput by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf("") }
    var decrypting by remember { mutableStateOf(false) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            localCameraDisabled = false
            onReEnableCameraPermission?.invoke()
            hasCameraPerm = true
            manualPasteMode = false
        } else {
            hasCameraPerm = false
            permDeniedOnce = true
            manualPasteMode = true
        }
    }

    DisposableEffect(lifecycleOwner, localCameraDisabled) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val systemGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                val effective = systemGranted && !localCameraDisabled
                if (effective && !hasCameraPerm) manualPasteMode = false
                hasCameraPerm = effective
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val pickQrImageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            errorText = ""
            val decoded = withContext(Dispatchers.IO) {
                runCatching {
                    val source = ImageDecoder.createSource(context.contentResolver, uri)
                    val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                        val longest = maxOf(info.size.width, info.size.height)
                        decoder.setTargetSampleSize(((longest - 1) / 2048 + 1).coerceAtLeast(1))
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                    try {
                        MusicQrCodec.decodeQrFromBitmap(bitmap)
                    } finally {
                        bitmap.recycle()
                    }
                }.getOrNull()
            }
            if (decoded != null && MusicQrTransfer.isValidTransferUri(decoded)) {
                scannedUri = decoded.trim()
                manualPasteMode = false
            } else {
                errorText = "未在所选图片中识别到有效的时弦音乐转移二维码（hc-music://v1/）"
            }
        }
    }

    if (showPermModal) {
        if (localCameraDisabled) {
            PermissionModalDialog(
                spec = AppPermissionModals.appPermissionLocallyDisabled(
                    permissionTitle = "相机扫码",
                    usageScene = "仅用于在本地实时扫描桌面端生成的加密音乐账号转移二维码，不拍照或上传画面。",
                ),
                onConfirm = {
                    showPermModal = false
                    localCameraDisabled = false
                    onReEnableCameraPermission?.invoke()
                    val systemGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                    if (systemGranted) {
                        hasCameraPerm = true
                        manualPasteMode = false
                    } else {
                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                },
                onDismiss = {
                    showPermModal = false
                    manualPasteMode = true
                },
            )
            return
        }
        PermissionModalDialog(
            spec = AppPermissionModals.camera(forSettings = permDeniedOnce),
            onConfirm = {
                showPermModal = false
                if (permDeniedOnce) {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                } else {
                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                }
            },
            onDismiss = {
                showPermModal = false
                manualPasteMode = true
            },
        )
        return
    }

    Dialog(
        onDismissRequest = { if (!decrypting) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            shape = RoundedCornerShape(24.dp),
            color = colors.surface,
            shadowElevation = 14.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("导入桌面端音乐账号", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Muted("离线 AES-256-GCM 加密 · 5 分钟有效", small = true)
                    }
                    ActionIcon(onClick = { if (!decrypting) onDismiss() }) {
                        Icon(AppIcons.Close, "关闭扫码导入")
                    }
                }

                if (scannedUri.isEmpty()) {
                    if (!manualPasteMode && hasCameraHardware && hasCameraPerm) {
                        // CameraX 实时扫码预览框
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(250.dp)
                                .clip(ContinuousRoundedShape(18.dp))
                                .background(Color(0xFF0B0B0D)),
                            contentAlignment = Alignment.Center,
                        ) {
                            CameraXQrPreview(
                                lifecycleOwner = lifecycleOwner,
                                onQrDetected = { raw ->
                                    if (scannedUri.isEmpty() && MusicQrTransfer.isValidTransferUri(raw)) {
                                        scannedUri = raw.trim()
                                        errorText = ""
                                    }
                                },
                                onCameraError = { msg ->
                                    errorText = msg
                                    manualPasteMode = true
                                },
                            )
                            Box(
                                modifier = Modifier
                                    .size(176.dp)
                                    .border(2.dp, colors.primary, RoundedCornerShape(16.dp)),
                            )
                            Text(
                                "对准桌面端时弦的音乐转移二维码",
                                fontSize = 11.sp,
                                color = Color.White,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 10.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color(0x99000000))
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    } else {
                        // 无缝降级：粘贴转移码输入框
                        var draftCode by remember { mutableStateOf("") }
                        OutlinedTextField(
                            value = draftCode,
                            onValueChange = { value ->
                                if (value.length <= MUSIC_TRANSFER_URI_LIMIT) {
                                    draftCode = value
                                    errorText = ""
                                } else {
                                    draftCode = ""
                                    errorText = "转移码过长，请重新复制"
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("粘贴加密转移码（hc-music://v1/...）") },
                            minLines = 3,
                            maxLines = 4,
                        )
                        PrimaryButton(
                            onClick = {
                                if (MusicQrTransfer.isValidTransferUri(draftCode)) {
                                    scannedUri = draftCode.trim()
                                    errorText = ""
                                } else {
                                    errorText = "请粘贴以 hc-music://v1/ 开头的有效转移码"
                                }
                            },
                            enabled = draftCode.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("下一步：输入 6 位确认码") }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlineButton(
                            onClick = { pickQrImageLauncher.launch(arrayOf("image/*")) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(AppIcons.Image, null, Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("相册选图", fontSize = 12.sp)
                        }
                        if (hasCameraHardware) {
                            OutlineButton(
                                onClick = {
                                    if (!hasCameraPerm) {
                                        showPermModal = true
                                    } else {
                                        manualPasteMode = !manualPasteMode
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(if (manualPasteMode) "切换相机扫码" else "粘贴转移码", fontSize = 12.sp)
                            }
                        }
                    }
                } else {
                    // 第二步：输入桌面端 6 位一次性数字确认码并本地离线解密
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.primaryContainer.copy(alpha = 0.55f),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(AppIcons.CheckCircleOutline, null, Modifier.size(18.dp), tint = colors.primary)
                            Text(
                                "已读取加密转移码，请输入桌面端显示的 6 位数字确认码完成本地解密。",
                                fontSize = 12.sp,
                                color = colors.onPrimaryContainer,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    OutlinedTextField(
                        value = pinInput,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        onValueChange = { raw -> pinInput = raw.filter { it in '0'..'9' }.take(6) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("6 位一次性数字确认码") },
                        placeholder = { Text("例如 482910") },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlineButton(
                            onClick = {
                                scannedUri = ""
                                pinInput = ""
                                errorText = ""
                            },
                            enabled = !decrypting,
                            modifier = Modifier.weight(1f),
                        ) { Text("重新扫码") }
                        PrimaryButton(
                            onClick = {
                                decrypting = true
                                errorText = ""
                                scope.launch {
                                    val res = withContext(Dispatchers.Default) {
                                        MusicQrTransfer.decryptBundle(scannedUri, pinInput)
                                    }
                                    decrypting = false
                                    res.onSuccess { bundle ->
                                        onImportedBundle(bundle)
                                    }.onFailure { err ->
                                        errorText = err.message ?: "解密失败，请核对 6 位确认码"
                                    }
                                }
                            },
                            enabled = !decrypting && MusicQrTransfer.isValidPin(pinInput),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(if (decrypting) "解密中…" else "离线解密导入")
                        }
                    }
                }

                if (errorText.isNotBlank()) {
                    Text(
                        text = errorText,
                        fontSize = 12.sp,
                        color = colors.error,
                        textAlign = TextAlign.Start,
                    )
                }
            }
        }
    }
}

@Composable
private fun CameraXQrPreview(
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    onQrDetected: (String) -> Unit,
    onCameraError: (String) -> Unit,
) {
    val latestCallback by rememberUpdatedState(onQrDetected)
    val latestError by rememberUpdatedState(onCameraError)
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var analysisRef by remember { mutableStateOf<ImageAnalysis?>(null) }
    val activeFlag = remember { java.util.concurrent.atomic.AtomicBoolean(true) }
    val zxingReader = remember {
        MultiFormatReader().apply {
            setHints(
                mapOf(
                    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                    DecodeHintType.CHARACTER_SET to "UTF-8",
                ),
            )
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            activeFlag.set(false)
            runCatching { analysisRef?.clearAnalyzer() }
            runCatching { cameraProviderRef?.unbindAll() }
            analysisExecutor.shutdown()
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            val previewView = PreviewView(ctx)
            val providerFuture = ProcessCameraProvider.getInstance(ctx)
            providerFuture.addListener(
                {
                    if (!activeFlag.get()) return@addListener
                    runCatching {
                        val cameraProvider = providerFuture.get()
                        cameraProviderRef = cameraProvider
                        val preview = Preview.Builder().build().also {
                            it.surfaceProvider = previewView.surfaceProvider
                        }
                        val analysis = ImageAnalysis.Builder()
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                            .also { imageAnalysis ->
                                analysisRef = imageAnalysis
                                imageAnalysis.setAnalyzer(analysisExecutor) { proxy ->
                                    try {
                                        if (!activeFlag.get()) return@setAnalyzer
                                        val plane = proxy.planes.firstOrNull()
                                        val rowStride = plane?.rowStride ?: 0
                                        val w = proxy.width
                                        val h = proxy.height
                                        if (plane != null && w > 0 && h > 0 && rowStride >= w) {
                                            val buf = plane.buffer
                                            buf.rewind()
                                            val rem = buf.remaining()
                                            val needed = (h - 1) * rowStride + w
                                            if (rem >= needed) {
                                                val targetLen = maxOf(rem, rowStride * h)
                                                val data = ByteArray(targetLen)
                                                buf.get(data, 0, rem)
                                                val source = PlanarYUVLuminanceSource(
                                                    data,
                                                    rowStride,
                                                    h,
                                                    0,
                                                    0,
                                                    w,
                                                    h,
                                                    false,
                                                )
                                                val res = runCatching {
                                                    zxingReader.decodeWithState(BinaryBitmap(HybridBinarizer(source)))
                                                }.getOrNull()
                                                if (res?.text != null && activeFlag.get()) {
                                                    val text = res.text
                                                    previewView.post {
                                                        if (activeFlag.get()) latestCallback(text)
                                                    }
                                                }
                                            }
                                        }
                                    } finally {
                                        zxingReader.reset()
                                        proxy.close()
                                    }
                                }
                            }
                        cameraProvider.unbindAll()
                        cameraProvider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            analysis,
                        )
                    }.onFailure {
                        if (activeFlag.get()) {
                            latestError("未能启动相机预览，已切换至相册选图或粘贴模式。")
                        }
                    }
                },
                ContextCompat.getMainExecutor(ctx),
            )
            previewView
        },
    )
}
