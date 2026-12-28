package com.hourchord.android

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

import android.os.SystemClock
import java.util.UUID
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.atomic.AtomicBoolean

/** 一个实例只接收一个调用，超时后仍由实际执行线程释放占用。 */
internal class LocalInferenceClient(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val lock = Any()
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "hc-infer-client").apply { isDaemon = true } }
    private val timers = ScheduledThreadPoolExecutor(1) { Thread(it, "hc-infer-timeout").apply { isDaemon = true } }
        .apply { removeOnCancelPolicy = true }
    private val occupied = AtomicBoolean()
    private var current: Link? = null
    private var idle: java.util.concurrent.ScheduledFuture<*>? = null
    private var closed = false
    private var activeToken: String? = null
    val deathCount = AtomicInteger()

    private inner class Link(val idleMs: Long) : ServiceConnection, IBinder.DeathRecipient {
        val ready = CountDownLatch(1)
        var bound = false
        var proxy: ILocalInferenceService? = null
        var counted = false
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder == null) return detach(this)
            synchronized(lock) {
                if (current !== this || proxy != null) return
                try {
                    binder.linkToDeath(this, 0)
                    proxy = ILocalInferenceService.Stub.asInterface(binder)
                    ready.countDown()
                    return
                } catch (_: RemoteException) { /* 服务已退出 */ }
            }
            detach(this, true)
        }
        override fun binderDied() = detach(this, true)
        override fun onServiceDisconnected(name: ComponentName?) = detach(this, true)
        override fun onBindingDied(name: ComponentName?) = detach(this, true)
        override fun onNullBinding(name: ComponentName?) = detach(this)
    }

    private fun detach(link: Link, died: Boolean = false) {
        synchronized(lock) {
            if (current !== link) return
            if (died && !link.counted) {
                link.counted = true
                deathCount.incrementAndGet()
            }
            current = null
            idle?.cancel(false)
            runCatching { link.proxy?.asBinder()?.unlinkToDeath(link, 0) }
            link.ready.countDown()
        }
        if (link.bound) runCatching { app.unbindService(link) }
    }

    private fun acquire(deadline: Long, debugIdleMs: Long?): Link? {
        val link = synchronized(lock) {
            if (closed) return null
            idle?.cancel(false)
            current ?: run {
                val timeout = if (BuildConfig.DEBUG && debugIdleMs != null) debugIdleMs.coerceIn(500, 120000)
                    else LocalInferenceService.DEFAULT_IDLE_TIMEOUT_MS
                val fresh = Link(timeout)
                current = fresh
                val intent = Intent(app, LocalInferenceService::class.java)
                if (BuildConfig.DEBUG) intent.putExtra(LocalInferenceService.EXTRA_DEBUG_IDLE_TIMEOUT_MS, timeout)
                fresh.bound = runCatching { app.bindService(intent, fresh, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
                if (!fresh.bound) {
                    current = null
                    return null
                }
                fresh
            }
        }
        if (!link.ready.await((deadline - SystemClock.elapsedRealtime()).coerceIn(0, 8000), TimeUnit.MILLISECONDS)) {
            detach(link)
            return null
        }
        if (link.proxy?.asBinder()?.isBinderAlive != true) {
            detach(link, true)
            return null
        }
        return synchronized(lock) { link.takeIf { it === current && !closed } }
    }

    private fun requireBackgroundThread() {
        check(Looper.myLooper() != Looper.getMainLooper()) { "禁止在主线程阻塞调用 :infer AIDL" }
    }

    private fun scheduleUnbindLocked() {
        val link = current ?: return
        idle?.cancel(false)
        if (closed) return
        idle = timers.schedule({
            synchronized(lock) {
                if (!occupied.get() && current === link) detach(link)
            }
        }, link.idleMs + 250, TimeUnit.MILLISECONDS)
    }

    private fun <T> rpc(
        timeoutMs: Long, debugIdleMs: Long?, token: String?, busy: T, failed: T, expired: T,
        call: (Link, ILocalInferenceService, Long) -> T,
    ): T {
        requireBackgroundThread()
        val duration = timeoutMs.coerceIn(100L, 600_000L)
        val deadline = SystemClock.elapsedRealtime() + duration
        val job = synchronized(lock) {
            if (closed) return failed
            if (!occupied.compareAndSet(false, true)) return busy
            activeToken = token
            executor.submit<T> {
                var link: Link? = null
                try {
                    link = acquire(deadline, debugIdleMs) ?: return@submit failed
                    if (SystemClock.elapsedRealtime() >= deadline) return@submit expired
                    val proxy = link.proxy ?: return@submit failed
                    if (synchronized(lock) { current !== link || closed || activeToken != token }) return@submit failed
                    call(link, proxy, deadline)
                } catch (e: Exception) {
                    link?.let { detach(it, e is DeadObjectException) }
                    failed
                } finally {
                    synchronized(lock) {
                        activeToken = null
                        occupied.set(false)
                        scheduleUnbindLocked()
                    }
                }
            }
        }
        return try {
            job.get((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L), TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            if (token != null) cancel(token)
            expired
        } catch (_: InterruptedException) {
            if (token != null) cancel(token)
            Thread.currentThread().interrupt()
            failed
        } catch (_: Exception) { failed }
    }

    private fun requestToBundle(
        request: LocalInferRequest,
        snapshot: InferDeviceGateSnapshot,
        foregroundUserInitiated: Boolean,
        debugSimulateCrash: Boolean,
    ): Bundle = Bundle().apply {
        putString(LocalInferenceService.KEY_REQUEST_ID, request.requestId)
        putString(LocalInferenceService.KEY_TASK_TYPE, request.taskType.name)
        putString(LocalInferenceService.KEY_PROMPT, request.prompt)
        putString(LocalInferenceService.KEY_GRAMMAR, request.grammar.digest)
        putInt(LocalInferenceService.KEY_CTX_SIZE, request.ctxSize)
        putInt(LocalInferenceService.KEY_THREADS, request.threads)
        putInt(LocalInferenceService.KEY_MAX_TOKENS, request.maxTokens)
        putBoolean(LocalInferenceService.KEY_CACHE_PROMPT, request.cachePrompt)
        putBoolean(LocalInferenceService.KEY_ENABLE_THINKING, request.enableThinking)
        putString(LocalInferenceService.KEY_SME_MODE, request.smeMode.name)
        putInt(LocalInferenceService.KEY_PREFIX_BLOCK_TOKENS, request.prefixCacheBlockTokens)
        putString(LocalInferenceService.KEY_MODEL_SHA256, request.modelSha256)
        putString(LocalInferenceService.KEY_DIAGNOSTIC_VARIANT, request.diagnosticBackendVariant)
        putString(LocalInferenceService.KEY_THERMAL_LEVEL, snapshot.thermalLevel.name)
        putBoolean(LocalInferenceService.KEY_POWER_SAVER, snapshot.powerSaverEnabled)
        putBoolean(LocalInferenceService.KEY_CHARGING, snapshot.charging)
        putInt(LocalInferenceService.KEY_BATTERY_PCT, snapshot.batteryPercent ?: -1)
        putBoolean(LocalInferenceService.KEY_VOICE_ACTIVE, snapshot.voiceOrRecordingActive)
        putBoolean(LocalInferenceService.KEY_MUSIC_PLAYING, snapshot.musicPlaying)
        putBoolean(LocalInferenceService.KEY_FOREGROUND_USER, foregroundUserInitiated)
        if (BuildConfig.DEBUG && debugSimulateCrash) {
            putBoolean(LocalInferenceService.KEY_DEBUG_SIMULATE_CRASH, true)
        }
    }

    fun healthCheck(timeoutMs: Long = 5000L, debugIdleTimeoutMs: Long? = null): InferHealthSnapshot? =
        rpc<InferHealthSnapshot?>(timeoutMs, debugIdleTimeoutMs, null, null, null, null) { _, proxy, _ ->
            val b = proxy.healthCheck() ?: return@rpc null
            with(LocalInferenceService) {
                val result = InferHealthSnapshot(
                    b.getInt(KEY_SERVICE_PID), b.getInt(KEY_SERVICE_UID, -1), b.getString(KEY_PROCESS_NAME).orEmpty(),
                    InferProcessState.valueOf(b.getString(KEY_STATE).orEmpty()), b.getBoolean(KEY_NATIVE_LIB_LOADED),
                    b.getInt(KEY_PROTOCOL_VERSION), b.getLong(KEY_IDLE_TIMEOUT_MS),
                )
                result.takeIf { it.protocolVersion == PROTOCOL_VERSION && it.serviceUid == android.os.Process.myUid() &&
                    it.servicePid > 0 && it.processName == app.packageName + ":infer" }
            }
        }

    fun infer(
        request: LocalInferRequest,
        deviceSnapshot: InferDeviceGateSnapshot,
        foregroundUserInitiated: Boolean = request.foregroundUserInitiated,
        timeoutMs: Long = 120_000L,
        debugSimulateCrash: Boolean = false,
    ): LocalInferResponse {
        requireBackgroundThread()
        val effectiveFg = foregroundUserInitiated || request.foregroundUserInitiated
        val effectiveReq = if (request.foregroundUserInitiated == effectiveFg) request
            else request.copy(foregroundUserInitiated = effectiveFg)
        evaluateInferHardwareGate(deviceSnapshot, effectiveFg)?.let {
            return effectiveReq.failure(LocalInferErrorCode.POLICY_BLOCKED, it)
        }
        val token = UUID.randomUUID().toString()
        return rpc(timeoutMs, null, token, effectiveReq.failure(LocalInferErrorCode.BUSY),
            effectiveReq.failure(LocalInferErrorCode.PROCESS_CRASHED), effectiveReq.failure(LocalInferErrorCode.TIMEOUT)) { _, proxy, deadline ->
            with(LocalInferenceService) {
                val b = requestToBundle(effectiveReq, deviceSnapshot, effectiveFg, debugSimulateCrash)
                b.putLong(KEY_DEADLINE, deadline)
                b.putString(KEY_TOKEN, token)
                b.putInt(KEY_PROTOCOL_VERSION, PROTOCOL_VERSION)
                val reply = proxy.infer(b)
                if (reply == null || reply.getString(KEY_TOKEN) != token ||
                    reply.getInt(KEY_PROTOCOL_VERSION) != PROTOCOL_VERSION || reply.getInt(KEY_SERVICE_PID) <= 0
                ) return@rpc effectiveReq.failure(LocalInferErrorCode.INVALID_RESPONSE)
                try {
                    LocalInferResponse(
                        reply.getString(KEY_REQUEST_ID).orEmpty(), reply.getBoolean(KEY_OK),
                        reply.getString(KEY_RAW_OUTPUT).orEmpty(),
                        reply.getString(KEY_ERROR_CODE)?.let(LocalInferErrorCode::valueOf),
                        reply.getString(KEY_POLICY_REASON)?.let(PolicyReason::valueOf),
                        reply.getLong(KEY_LATENCY_MS), reply.getBoolean(KEY_FALLBACK_TO_RULES, true),
                        reply.getString(KEY_SME_MODE_USED)?.let(SmeMode::valueOf), reply.getInt(KEY_SERVICE_PID),
                        reply.getString(KEY_BACKEND_VARIANT).orEmpty(),
                    ).checkedFor(effectiveReq)
                } catch (_: IllegalArgumentException) { effectiveReq.failure(LocalInferErrorCode.INVALID_RESPONSE) }
            }
        }
    }

    private fun cancel(token: String) {
        val link = synchronized(lock) {
            if (activeToken != token) return
            activeToken = null
            current
        } ?: return
        try { link.proxy?.cancelRequest(token) } catch (e: RemoteException) { detach(link, e is DeadObjectException) }
    }

    fun cancelAll() { synchronized(lock) { activeToken }?.let { cancel(it) } }

    fun unloadModel(): Boolean {
        requireBackgroundThread()
        val link = synchronized(lock) { current } ?: return false
        if (occupied.get()) {
            cancelAll()
            return false
        }
        return rpc(5000L, null, null, false, false, false) { _, proxy, _ ->
            proxy === link.proxy && proxy.unloadModel()?.getBoolean(LocalInferenceService.KEY_UNLOADED) == true
        }
    }

    // 受控切档回收：先请服务端卸载并排期退出，再无死亡计数解绑并等待旧进程彻底结束。
    fun recycleForModeSwitch(timeoutMs: Long = 5_000L): Boolean {
        requireBackgroundThread()
        val bound = synchronized(lock) { current } ?: return true
        if (occupied.get()) return false
        return rpc(timeoutMs, null, null, false, false, false) { link, proxy, _ ->
            if (link !== bound) return@rpc false
            val rawBinder = proxy.asBinder()
            val exitLatch = CountDownLatch(1)
            val exitWatch = IBinder.DeathRecipient { exitLatch.countDown() }
            try {
                rawBinder.linkToDeath(exitWatch, 0)
            } catch (_: RemoteException) {
                exitLatch.countDown()
            }
            try {
                val reply = proxy.recycleIdleProcess()
                if (reply?.getBoolean(LocalInferenceService.KEY_RECYCLED) != true) return@rpc false
                detach(link, died = false)
                exitLatch.await(2_000L, TimeUnit.MILLISECONDS)
            } finally {
                runCatching { rawBinder.unlinkToDeath(exitWatch, 0) }
            }
        }
    }

    fun unbind() = close()

    override fun close() {
        val link = synchronized(lock) { closed = true; current }
        cancelAll()
        if (link != null) detach(link)
        executor.shutdown()
        timers.shutdownNow()
    }
}
