package br.com.nyfari.fusionmonitorapp.ui.dashboard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import br.com.nyfari.fusionmonitorapp.MainActivity
import br.com.nyfari.fusionmonitorapp.R
import br.com.nyfari.fusionmonitorapp.databinding.ActivityDashboardBinding
import br.com.nyfari.fusionmonitorapp.databinding.DialogDashboardSettingsBinding
import br.com.nyfari.fusionmonitorapp.discovery.MdnsDiscoveryClient
import br.com.nyfari.fusionmonitorapp.history.MetricSeries
import br.com.nyfari.fusionmonitorapp.history.MetricsHistoryBuffer
import br.com.nyfari.fusionmonitorapp.protocol.MetricsSnapshot
import br.com.nyfari.fusionmonitorapp.protocol.ProtocolConstants
import br.com.nyfari.fusionmonitorapp.protocol.VersionCompatibility
import br.com.nyfari.fusionmonitorapp.session.ConnectionStatus
import br.com.nyfari.fusionmonitorapp.session.MultiPcSessionPool
import br.com.nyfari.fusionmonitorapp.session.SessionManager
import br.com.nyfari.fusionmonitorapp.session.SessionObserver
import br.com.nyfari.fusionmonitorapp.session.SessionRegistry
import br.com.nyfari.fusionmonitorapp.session.SessionState
import br.com.nyfari.fusionmonitorapp.session.SessionTarget
import br.com.nyfari.fusionmonitorapp.storage.AndroidCredentialStore
import br.com.nyfari.fusionmonitorapp.storage.AppPreferences
import br.com.nyfari.fusionmonitorapp.ui.common.WindowInsetsHelper
import br.com.nyfari.fusionmonitorapp.ui.multipc.MultiPcDashboardActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dashboard de monitoramento em tempo real fiel a `docs/nyfusion-mobile.html`.
 *
 * Comportamentos implementados:
 * - Responsivo para modo Retrato (celular) e Paisagem ("Painel de Mesa" sem rolagem).
 * - Exibe contador de FPS e frametime somente quando `frame.active == true`, reorganizando
 *   automaticamente o layout quando nenhum jogo está em execução.
 * - Cores térmicas dinâmicas (`≥ 75°C` atenção, `≥ 85°C` crítico), ocultação de sensores `null`
 *   e diferenciação de `0 RPM` (`Zero-RPM`).
 * - Modo Ambiente (`#000000`) após 2 min sem jogo e proteção contra burn-in (`±2px/min`).
 */
class DashboardActivity : AppCompatActivity(), SessionObserver {

    private lateinit var binding: ActivityDashboardBinding
    private lateinit var credentialStore: AndroidCredentialStore
    private lateinit var appPreferences: AppPreferences
    private lateinit var sessionPool: MultiPcSessionPool
    private lateinit var sessionManager: SessionManager
    private var usingPoolSession: Boolean = false
    private var mdnsFallbackClient: MdnsDiscoveryClient? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    // Buffers reutilizáveis para atualizar SparklineView sem alocações por frame
    private val sparkTimestamps = LongArray(MetricsHistoryBuffer.DEFAULT_CAPACITY)
    private val sparkValues = FloatArray(MetricsHistoryBuffer.DEFAULT_CAPACITY)

    private var lastGameActive: Boolean? = null
    private var ambientVisible: Boolean = false
    private var noGameSinceMs: Long = 0L
    private var burnInStep: Int = 0
    private var pausedInBackground: Boolean = false
    private var activeServerIdForResume: String? = null
    private var wifiReceiverRegistered: Boolean = false

    private val connectivityReceiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context?, intent: Intent?) {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val activeNet = cm.activeNetworkInfo
            if (activeNet != null && activeNet.isConnected) {
                val status = sessionManager.currentState.status
                if (status == ConnectionStatus.RECONNECTING || status == ConnectionStatus.STALE) {
                    sessionManager.reconnectNow()
                }
            }
        }
    }

    private val ambientClockTick = object : Runnable {
        override fun run() {
            if (ambientVisible) {
                binding.ambient.tvAmbientClock.text = clockFormat.format(Date())
            } else if (
                appPreferences.ambientModeEnabled &&
                noGameSinceMs > 0L &&
                sessionManager.currentState.status == ConnectionStatus.ONLINE &&
                System.currentTimeMillis() - noGameSinceMs >= AMBIENT_IDLE_TIMEOUT_MS
            ) {
                setAmbientMode(true)
            }
            mainHandler.postDelayed(this, 1_000L)
        }
    }

    private val burnInTick = object : Runnable {
        override fun run() {
            if (appPreferences.burnInProtectionEnabled) {
                burnInStep++
                val dx = ((burnInStep % 3) - 1) * 2f
                val dy = (((burnInStep shr 1) % 3) - 1) * 2f
                binding.dashboardContent.animate().translationX(dx).translationY(dy).setDuration(1500).start()
                binding.ambient.ambientInner.animate().translationX(dx).translationY(dy).setDuration(1500).start()
            } else {
                binding.dashboardContent.translationX = 0f
                binding.dashboardContent.translationY = 0f
                binding.ambient.ambientInner.translationX = 0f
                binding.ambient.ambientInner.translationY = 0f
            }
            mainHandler.postDelayed(this, BURN_IN_SHIFT_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowInsetsHelper.enableImmersiveFullscreen(this)
        binding = ActivityDashboardBinding.inflate(layoutInflater)
        setContentView(binding.root)
        WindowInsetsHelper.applySystemBarPadding(binding.dashboardContent)
        WindowInsetsHelper.applySystemBarPadding(binding.ambient.ambientInner)

        credentialStore = AndroidCredentialStore(this)
        appPreferences = AppPreferences(this)
        val versionName = resolveVersionName()
        sessionPool = SessionRegistry.obtainPool(this, versionName)

        val initialServerId = savedInstanceState?.getString(STATE_SERVER_ID)
            ?: intent.getStringExtra(EXTRA_SERVER_ID)?.takeIf { intent.getStringExtra(EXTRA_MODE) == MODE_SAVED }
        if (!initialServerId.isNullOrBlank()) {
            usingPoolSession = true
            sessionManager = SessionRegistry.obtainForServer(this, initialServerId, versionName)
        } else {
            usingPoolSession = false
            sessionManager = SessionRegistry.obtain(this, versionName)
        }

        configureStaticStyles()
        configureListeners()
        applyKeepScreenOn()
        applyGameModeLayout(gameActive = false, force = true)
        applyAmbientResponsiveLayout()

        if (savedInstanceState == null) {
            startFromIntent(intent)
        } else {
            activeServerIdForResume = savedInstanceState.getString(STATE_SERVER_ID)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SERVER_ID, activeServerIdForResume ?: sessionManager.currentState.serverId)
    }

    override fun onStart() {
        super.onStart()
        sessionPool.acquireLease(LEASE_OWNER_ID)

        if (pausedInBackground) {
            pausedInBackground = false
            val sid = activeServerIdForResume ?: sessionManager.currentState.serverId
            val saved = sid?.let { credentialStore.getByServerId(it) }
            if (saved != null) {
                usingPoolSession = true
                sessionManager = sessionPool.ensureConnected(
                    pc = saved,
                    requestedIntervalMs = resolvePreferredInterval(saved.preferredIntervalMs)
                )
            } else if (sessionManager.currentState.status == ConnectionStatus.ONLINE) {
                // Conexão ainda ativa: solicita snapshot imediato (§12.10)
                sessionManager.requestSnapshot()
            }
        } else if (usingPoolSession && sessionManager.currentState.status == ConnectionStatus.ONLINE) {
            sessionManager.requestSnapshot()
        }

        binding.header.btnOpenMultiPc.visibility =
            if (credentialStore.getAll().isNotEmpty()) View.VISIBLE else View.GONE

        sessionManager.addObserver(this)
        registerWifiReceiver()
        mainHandler.post(ambientClockTick)
        mainHandler.postDelayed(burnInTick, BURN_IN_SHIFT_INTERVAL_MS)
    }

    override fun onResume() {
        super.onResume()
        WindowInsetsHelper.applyImmersiveSystemUi(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            WindowInsetsHelper.applyImmersiveSystemUi(this)
        }
    }

    override fun onStop() {
        mainHandler.removeCallbacks(ambientClockTick)
        mainHandler.removeCallbacks(burnInTick)
        unregisterWifiReceiver()
        stopMdnsFallback()
        sessionManager.removeObserver(this)

        // Só libera lease / desconecta fora de rotação; alternar para Multi-PC mantém sessões vivas
        if (!isChangingConfigurations) {
            activeServerIdForResume = sessionManager.currentState.serverId ?: activeServerIdForResume
            if (!isFinishing) {
                pausedInBackground = true
            }
            if (!usingPoolSession) {
                sessionManager.disconnect()
            }
            sessionPool.releaseLease(LEASE_OWNER_ID)
        }
        super.onStop()
    }

    override fun onStateChanged(state: SessionState) {
        runOnUiThread {
            if (isFinishing) return@runOnUiThread
            renderSessionState(state)
        }
    }

    override fun onSnapshotReceived(snapshot: MetricsSnapshot) {
        runOnUiThread {
            if (isFinishing) return@runOnUiThread
            renderSnapshot(snapshot, sessionManager.currentState)
        }
    }

    private fun configureStaticStyles() {
        binding.cardFps.sparkFps.setAccentColor(ContextCompat.getColor(this, R.color.ny_fps))
        binding.cardFps.sparkFps.setRange(0f, 144f, auto = true)

        binding.cardGpu.sparkGpu.setAccentColor(ContextCompat.getColor(this, R.color.ny_gpu))
        binding.cardGpu.sparkGpu.setRange(0f, 100f, auto = false)
        binding.cardGpu.barVram.setFillColor(ContextCompat.getColor(this, R.color.ny_gpu))

        binding.cardCpu.sparkCpu.setAccentColor(ContextCompat.getColor(this, R.color.ny_cpu))
        binding.cardCpu.sparkCpu.setRange(0f, 100f, auto = false)

        binding.cardRam.sparkRam.setAccentColor(ContextCompat.getColor(this, R.color.ny_ram))
        binding.cardRam.sparkRam.setRange(0f, 100f, auto = false)
        binding.cardRam.barRam.setFillColor(ContextCompat.getColor(this, R.color.ny_ram))
    }

    private fun configureListeners() {
        binding.header.btnOpenMultiPc.setOnClickListener {
            startActivity(MultiPcDashboardActivity.createIntent(this))
        }
        binding.header.btnIntervalChip.setOnClickListener { showSettingsDialog() }
        binding.header.btnSettings.setOnClickListener { showSettingsDialog() }
        binding.header.btnBannerAction.setOnClickListener {
            when (sessionManager.currentState.status) {
                ConnectionStatus.REVOKED, ConnectionStatus.ERROR -> finish()
                else -> sessionManager.reconnectNow()
            }
        }
        binding.ambient.ambientOverlay.setOnClickListener {
            setAmbientMode(false)
            noGameSinceMs = System.currentTimeMillis()
        }
    }

    private fun startFromIntent(intent: Intent) {
        when (intent.getStringExtra(EXTRA_MODE)) {
            MODE_SAVED -> {
                val serverId = intent.getStringExtra(EXTRA_SERVER_ID).orEmpty()
                val saved = credentialStore.getByServerId(serverId)
                if (saved == null) {
                    Toast.makeText(this, "PC salvo não encontrado.", Toast.LENGTH_SHORT).show()
                    finish()
                    return
                }
                activeServerIdForResume = saved.serverId
                appPreferences.lastSinglePcServerId = saved.serverId
                usingPoolSession = true
                sessionManager = sessionPool.ensureConnected(
                    pc = saved,
                    requestedIntervalMs = resolvePreferredInterval(saved.preferredIntervalMs)
                )
            }

            MODE_PAIR_CODE -> {
                val hosts = intent.getStringArrayListExtra(EXTRA_HOSTS).orEmpty()
                val port = intent.getIntExtra(EXTRA_PORT, ProtocolConstants.DEFAULT_PORT)
                val path = intent.getStringExtra(EXTRA_PATH) ?: ProtocolConstants.DEFAULT_PATH
                val serverId = intent.getStringExtra(EXTRA_SERVER_ID).orEmpty()
                val code = intent.getStringExtra(EXTRA_CODE).orEmpty()
                val pcName = intent.getStringExtra(EXTRA_PC_NAME).orEmpty()
                val deviceName = intent.getStringExtra(EXTRA_DEVICE_NAME) ?: appPreferences.deviceName
                activeServerIdForResume = serverId
                sessionManager.connect(
                    SessionTarget.PairByCode(
                        hosts = hosts,
                        port = port,
                        path = path,
                        expectedServerId = serverId,
                        code = code,
                        deviceName = deviceName,
                        pcNameHint = pcName
                    )
                )
            }

            MODE_PAIR_PIN -> {
                val hosts = intent.getStringArrayListExtra(EXTRA_HOSTS).orEmpty()
                val port = intent.getIntExtra(EXTRA_PORT, ProtocolConstants.DEFAULT_PORT)
                val path = intent.getStringExtra(EXTRA_PATH) ?: ProtocolConstants.DEFAULT_PATH
                val expectedId = intent.getStringExtra(EXTRA_SERVER_ID)
                val pin = intent.getStringExtra(EXTRA_PIN).orEmpty()
                val pcName = intent.getStringExtra(EXTRA_PC_NAME).orEmpty()
                val deviceName = intent.getStringExtra(EXTRA_DEVICE_NAME) ?: appPreferences.deviceName
                activeServerIdForResume = expectedId
                sessionManager.connect(
                    SessionTarget.PairByPin(
                        hosts = hosts,
                        port = port,
                        path = path,
                        expectedServerId = expectedId,
                        pin = pin,
                        deviceName = deviceName,
                        pcNameHint = pcName
                    )
                )
            }

            else -> finish()
        }
    }

    private fun renderSessionState(state: SessionState) {
        if (state.serverId != null) {
            activeServerIdForResume = state.serverId
            appPreferences.lastSinglePcServerId = state.serverId
            if (!usingPoolSession && state.status == ConnectionStatus.ONLINE) {
                SessionRegistry.promotePairingSession(this, state.serverId, sessionManager, resolveVersionName())
                usingPoolSession = true
                binding.header.btnOpenMultiPc.visibility = View.VISIBLE
            }
        }

        binding.header.tvPcName.text = state.pcName.ifBlank { "PC" }
        binding.header.btnIntervalChip.text = "${DashboardFormatter.formatIntervalLabel(state.effectiveIntervalMs)} ▾"

        val isOnline = state.status == ConnectionStatus.ONLINE
        binding.header.statusDot.setBackgroundResource(
            if (isOnline) R.drawable.bg_dot_online else R.drawable.bg_dot_offline
        )

        val isStaleOrOffline = state.status == ConnectionStatus.STALE ||
            state.status == ConnectionStatus.RECONNECTING ||
            state.status == ConnectionStatus.ERROR ||
            state.status == ConnectionStatus.REVOKED
        binding.gridRoot.alpha = if (isStaleOrOffline && state.latestSnapshot != null) 0.42f else 1.0f

        applyKeepScreenOn(state.status)
        updateHeaderSubtitle(state)
        updateBanner(state)

        // Ativa redescoberta mDNS em caso de reconexão para detectar troca de IP via DHCP (§12.1)
        if (state.status == ConnectionStatus.RECONNECTING || state.status == ConnectionStatus.STALE) {
            startMdnsFallback(state.serverId)
        } else {
            stopMdnsFallback()
        }

        if (state.status == ConnectionStatus.UNPAIRED) {
            val sid = state.serverId ?: activeServerIdForResume
            if (usingPoolSession && !sid.isNullOrBlank()) {
                sessionPool.removeAndRelease(sid)
            }
            Toast.makeText(this, "PC esquecido com sucesso.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val snap = state.latestSnapshot
        if (snap != null) {
            renderSnapshot(snap, state)
        }
    }

    private fun updateHeaderSubtitle(state: SessionState) {
        val rttPart = state.rttMs?.let { " · $it ms" }.orEmpty()
        val snap = state.latestSnapshot
        binding.header.tvConnSub.text = when (state.status) {
            ConnectionStatus.ONLINE -> {
                if (snap != null && !snap.hardwareValid) {
                    "Online$rttPart · Carregando sensores…"
                } else if (snap != null && !snap.frame.active && snap.frame.status.isNotBlank()) {
                    "Online$rttPart · ${snap.frame.status}"
                } else {
                    "Online$rttPart"
                }
            }
            ConnectionStatus.CONNECTING -> "Conectando…"
            ConnectionStatus.AUTHENTICATING -> "Autenticando…"
            ConnectionStatus.STALE -> "Sem resposta"
            ConnectionStatus.RECONNECTING -> "Reconectando…"
            ConnectionStatus.REVOKED -> "Dispositivo revogado"
            ConnectionStatus.ERROR -> "Erro de conexão"
            ConnectionStatus.IDLE -> "Desconectado"
            ConnectionStatus.UNPAIRED -> "Despareado"
        }
    }

    private fun updateBanner(state: SessionState) {
        val banner = binding.header.bannerContainer
        val text = binding.header.tvBannerText
        val action = binding.header.btnBannerAction

        when {
            state.status == ConnectionStatus.RECONNECTING || state.status == ConnectionStatus.STALE -> {
                banner.visibility = View.VISIBLE
                text.text = state.errorMessage ?: "Reconectando ao PC…"
                action.text = "Tentar agora"
                action.visibility = View.VISIBLE
            }
            state.status == ConnectionStatus.REVOKED || state.status == ConnectionStatus.ERROR -> {
                banner.visibility = View.VISIBLE
                text.text = state.errorMessage ?: "Não foi possível manter a conexão com o PC."
                action.text = "Voltar"
                action.visibility = View.VISIBLE
            }
            state.compatibility == VersionCompatibility.APP_OUTDATED -> {
                banner.visibility = View.VISIBLE
                text.text = "O PC usa uma versão mais nova do protocolo. Atualize o NyFusion Mobile."
                action.visibility = View.GONE
            }
            state.compatibility == VersionCompatibility.DESKTOP_OUTDATED -> {
                banner.visibility = View.VISIBLE
                text.text = "Atualize o NyFusion Monitor no PC para melhor compatibilidade."
                action.visibility = View.GONE
            }
            else -> {
                banner.visibility = View.GONE
            }
        }
    }

    private fun renderSnapshot(snapshot: MetricsSnapshot, state: SessionState) {
        updateHeaderSubtitle(state)

        // Adapta automaticamente o layout quando um jogo/FPS entra ou sai de execução
        val gameActive = snapshot.frame.active
        val hasFpsData = gameActive ||
            (snapshot.frame.fps != null && snapshot.frame.fps.isFinite() && snapshot.frame.fps > 0.0)
        applyGameModeLayout(gameActive = gameActive, force = false)

        if (hasFpsData) {
            noGameSinceMs = 0L
            if (ambientVisible) setAmbientMode(false)
        } else if (noGameSinceMs == 0L && state.status == ConnectionStatus.ONLINE) {
            noGameSinceMs = System.currentTimeMillis()
        }

        if (!snapshot.hardwareValid) {
            renderLoadingHardwareState()
            return
        }

        val history = sessionManager.getHistoryBuffer()

        // 1. FRAME / FPS (só visível quando gameActive == true)
        if (gameActive) {
            val frame = snapshot.frame
            binding.cardFps.tvGameName.text = frame.process.ifBlank { "Jogo ativo" }
            bindOptionalPill(binding.cardFps.tvGameApi, frame.api)

            val isNarrowPortrait = !isLandscape() && resources.configuration.screenWidthDp < 480
            bindOptionalPill(
                binding.cardFps.tvPresentMode,
                if (isNarrowPortrait) "" else frame.presentMode
            )

            binding.cardFps.tvFpsValue.text = DashboardFormatter.formatInteger(frame.fps)
            binding.cardFps.tvFpsLow.text = DashboardFormatter.formatInteger(frame.onePercentLowFps)
            binding.cardFps.tvFrameTime.text = if (frame.frameTimeMs != null) {
                "${DashboardFormatter.formatOneDecimal(frame.frameTimeMs)} ms"
            } else {
                "—"
            }

            val fpsCount = history.copySeriesInto(MetricSeries.FPS, sparkTimestamps, sparkValues)
            binding.cardFps.sparkFps.setData(sparkValues, fpsCount)
        }

        // 2. GPU
        val gpu = snapshot.gpu
        binding.cardGpu.tvGpuModel.text = gpu.model.ifBlank { "GPU" }
        bindOptionalPill(binding.cardGpu.tvGpuVendor, gpu.vendor)
        binding.cardGpu.tvGpuUsage.text = DashboardFormatter.formatInteger(gpu.usage)

        bindNullableMetric(binding.cardGpu.boxGpuTemp, binding.cardGpu.tvGpuTemp, gpu.tempC) {
            binding.cardGpu.tvGpuTemp.setTextColor(colorForThermal(DashboardFormatter.thermalLevel(it)))
            DashboardFormatter.formatTemp(it)
        }
        bindNullableMetric(binding.cardGpu.boxGpuHotspot, binding.cardGpu.tvGpuHotspot, gpu.hotspotC) {
            binding.cardGpu.tvGpuHotspot.setTextColor(colorForThermal(DashboardFormatter.thermalLevel(it)))
            DashboardFormatter.formatTemp(it)
        }
        bindNullableMetric(binding.cardGpu.boxGpuClock, binding.cardGpu.tvGpuClock, gpu.freqMHz) {
            DashboardFormatter.formatInteger(it)
        }
        bindNullableMetric(binding.cardGpu.boxGpuPower, binding.cardGpu.tvGpuPower, gpu.powerW) {
            DashboardFormatter.formatWatts(it)
        }
        bindNullableMetric(binding.cardGpu.boxGpuFan, binding.cardGpu.tvGpuFan, gpu.fanRpm) { rpm ->
            // 0 RPM = Zero-RPM real; null = oculto (§10.3)
            binding.cardGpu.tvGpuFanLabel.text = if (rpm <= 0.5) "Zero-RPM" else "ventoinha"
            DashboardFormatter.formatRpm(rpm)
        }
        bindNullableMetric(binding.cardGpu.boxGpuVolt, binding.cardGpu.tvGpuVolt, gpu.voltageMv) {
            DashboardFormatter.formatInteger(it)
        }

        val hasAnyGpuStat = gpu.freqMHz != null || gpu.powerW != null || gpu.fanRpm != null || gpu.voltageMv != null
        binding.cardGpu.gpuStatsRow.visibility = if (hasAnyGpuStat) View.VISIBLE else View.GONE

        if (gpu.vramTotalMB > 0 && gpu.vramUsedMB != null) {
            binding.cardGpu.boxVram.visibility = View.VISIBLE
            binding.cardGpu.barVram.setProgressPercent((gpu.vramUsedMB / gpu.vramTotalMB.toDouble()) * 100.0)
            binding.cardGpu.tvVramText.text = DashboardFormatter.formatVramSummary(gpu.vramUsedMB, gpu.vramTotalMB)
        } else {
            binding.cardGpu.boxVram.visibility = View.GONE
        }

        val gpuCount = history.copySeriesInto(MetricSeries.GPU_USAGE, sparkTimestamps, sparkValues)
        binding.cardGpu.sparkGpu.setData(sparkValues, gpuCount)

        // 3. CPU
        val cpu = snapshot.cpu
        binding.cardCpu.tvCpuModel.text = cpu.name.ifBlank { "CPU" }
        bindOptionalPill(
            binding.cardCpu.tvCpuCores,
            if (cpu.cores > 0 && cpu.threads > 0) "${cpu.cores}C / ${cpu.threads}T" else ""
        )
        binding.cardCpu.tvCpuUsage.text = DashboardFormatter.formatInteger(cpu.usage)
        binding.cardCpu.tvCpuClock.text = DashboardFormatter.formatGhz(cpu.freqMHz)

        val effectiveCpuTemp = cpu.tempC ?: cpu.pkgTempC
        bindNullableMetric(binding.cardCpu.boxCpuTemp, binding.cardCpu.tvCpuTemp, effectiveCpuTemp) {
            binding.cardCpu.tvCpuTemp.setTextColor(colorForThermal(DashboardFormatter.thermalLevel(it)))
            DashboardFormatter.formatTemp(it)
        }
        bindNullableMetric(binding.cardCpu.boxCpuPower, binding.cardCpu.tvCpuPower, cpu.powerW) {
            DashboardFormatter.formatWatts(it)
        }

        val cpuCount = history.copySeriesInto(MetricSeries.CPU_USAGE, sparkTimestamps, sparkValues)
        binding.cardCpu.sparkCpu.setData(sparkValues, cpuCount)

        val showThreads = cpu.perThread.isNotEmpty() &&
            (!isLandscape() || resources.configuration.screenHeightDp >= 560 || !gameActive)
        binding.cardCpu.cpuThreadBars.visibility = if (showThreads) View.VISIBLE else View.GONE
        if (showThreads) {
            binding.cardCpu.cpuThreadBars.setThreads(cpu.perThread)
        }

        // 4. MEMÓRIA RAM
        val mem = snapshot.memory
        binding.cardRam.tvRamTotalLabel.text =
            if (mem.totalBytes > 0L) DashboardFormatter.formatGibFromBytes(mem.totalBytes) else ""
        binding.cardRam.tvRamUsage.text = DashboardFormatter.formatOneDecimal(mem.usage)
        binding.cardRam.tvRamUsed.text = DashboardFormatter.formatGibFromBytes(mem.usedBytes)
        binding.cardRam.tvRamFree.text = DashboardFormatter.formatGibFromBytes(mem.freeBytes)
        binding.cardRam.barRam.setProgressPercent(mem.usage)
        binding.cardRam.tvRamSummary.text = DashboardFormatter.formatRamSummary(mem.usedBytes, mem.totalBytes)

        val ramCount = history.copySeriesInto(MetricSeries.MEMORY_USAGE, sparkTimestamps, sparkValues)
        binding.cardRam.sparkRam.setData(sparkValues, ramCount)

        // 5. Resumo grande e legível do Modo Relógio / Ambiente (CPU, GPU e RAM)
        val mutedColor = ContextCompat.getColor(this, R.color.ny_ambient_label)

        binding.ambient.tvAmbientCpuUsage.text = "${DashboardFormatter.formatInteger(cpu.usage)}%"
        binding.ambient.tvAmbientCpuTemp.text = DashboardFormatter.formatTemp(effectiveCpuTemp)
        binding.ambient.tvAmbientCpuTemp.setTextColor(
            if (effectiveCpuTemp != null && effectiveCpuTemp.isFinite()) {
                colorForThermal(DashboardFormatter.thermalLevel(effectiveCpuTemp))
            } else {
                mutedColor
            }
        )

        binding.ambient.tvAmbientGpuUsage.text =
            if (gpu.usage != null && gpu.usage.isFinite()) "${DashboardFormatter.formatInteger(gpu.usage)}%" else "—"
        binding.ambient.tvAmbientGpuTemp.text = DashboardFormatter.formatTemp(gpu.tempC)
        binding.ambient.tvAmbientGpuTemp.setTextColor(
            if (gpu.tempC != null && gpu.tempC.isFinite()) {
                colorForThermal(DashboardFormatter.thermalLevel(gpu.tempC))
            } else {
                mutedColor
            }
        )

        binding.ambient.tvAmbientRamUsed.text =
            if (mem.totalBytes > 0L) DashboardFormatter.formatGibFromBytes(mem.usedBytes) else "—"
        binding.ambient.tvAmbientRamSub.text =
            DashboardFormatter.formatRamTotalAndPercent(mem.totalBytes, mem.usage)
    }

    private fun renderLoadingHardwareState() {
        binding.cardGpu.tvGpuUsage.text = "—"
        binding.cardCpu.tvCpuUsage.text = "—"
        binding.cardRam.tvRamUsage.text = "—"
        binding.ambient.tvAmbientCpuUsage.text = "—"
        binding.ambient.tvAmbientCpuTemp.text = "—"
        binding.ambient.tvAmbientGpuUsage.text = "—"
        binding.ambient.tvAmbientGpuTemp.text = "—"
        binding.ambient.tvAmbientRamUsed.text = "—"
        binding.ambient.tvAmbientRamSub.text = "—"
    }

    /**
     * Ajusta orientação e tipografia do Modo Relógio (CPU, GPU e RAM) para ocupar bem telas
     * paisagem (ex.: tablet HP 7.1 1024×600 dentro do gabinete) sem cortar textos em celulares retrato.
     */
    private fun applyAmbientResponsiveLayout() {
        val screenW = resources.configuration.screenWidthDp.coerceAtLeast(320)
        val screenH = resources.configuration.screenHeightDp.coerceAtLeast(320)
        val useHorizontalRow = isLandscape() || screenW >= 540

        if (useHorizontalRow) {
            val gapPx = dp(14)
            binding.ambient.ambientMetricsRow.orientation = LinearLayout.HORIZONTAL
            setLinearChildParams(binding.ambient.ambientCardCpu, 0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f, gapPx, 0)
            setLinearChildParams(binding.ambient.ambientCardGpu, 0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f, gapPx, 0)
            setLinearChildParams(binding.ambient.ambientCardRam, 0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f, 0, 0)

            val clockSp = (screenH * 0.18f).coerceIn(72f, 132f)
            val usageSp = (screenH * 0.082f).coerceIn(36f, 64f)
            val ramSp = (screenH * 0.070f).coerceIn(30f, 54f)
            val tempSp = (screenH * 0.048f).coerceIn(22f, 38f)
            val subSp = (screenH * 0.036f).coerceIn(16f, 28f)
            val labelSp = (screenH * 0.027f).coerceIn(14f, 20f)

            applyAmbientTextSizes(clockSp, labelSp, usageSp, ramSp, tempSp, subSp)
        } else {
            val gapPx = dp(10)
            binding.ambient.ambientMetricsRow.orientation = LinearLayout.VERTICAL
            setLinearChildParams(binding.ambient.ambientCardCpu, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0f, 0, gapPx)
            setLinearChildParams(binding.ambient.ambientCardGpu, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0f, 0, gapPx)
            setLinearChildParams(binding.ambient.ambientCardRam, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0f, 0, 0)

            applyAmbientTextSizes(
                clockSp = (screenH * 0.095f).coerceIn(58f, 84f),
                labelSp = 14f,
                usageSp = 36f,
                ramSp = 32f,
                tempSp = 22f,
                subSp = 16f
            )
        }
    }

    private fun applyAmbientTextSizes(
        clockSp: Float,
        labelSp: Float,
        usageSp: Float,
        ramSp: Float,
        tempSp: Float,
        subSp: Float
    ) {
        binding.ambient.tvAmbientClock.setTextSize(TypedValue.COMPLEX_UNIT_SP, clockSp)
        binding.ambient.tvAmbientCpuLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, labelSp)
        binding.ambient.tvAmbientGpuLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, labelSp)
        binding.ambient.tvAmbientRamLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, labelSp)
        binding.ambient.tvAmbientCpuUsage.setTextSize(TypedValue.COMPLEX_UNIT_SP, usageSp)
        binding.ambient.tvAmbientGpuUsage.setTextSize(TypedValue.COMPLEX_UNIT_SP, usageSp)
        binding.ambient.tvAmbientRamUsed.setTextSize(TypedValue.COMPLEX_UNIT_SP, ramSp)
        binding.ambient.tvAmbientCpuTemp.setTextSize(TypedValue.COMPLEX_UNIT_SP, tempSp)
        binding.ambient.tvAmbientGpuTemp.setTextSize(TypedValue.COMPLEX_UNIT_SP, tempSp)
        binding.ambient.tvAmbientRamSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, subSp)
    }

    /**
     * Reorganiza o layout automaticamente entre os 4 estados responsivos de `docs/nyfusion-mobile.html`:
     * - Paisagem + jogo ativo: FRAME à esquerda (1.25) + GPU/CPU/RAM empilhados à direita (1.0), sem sparklines secundários.
     * - Paisagem + sem jogo: FRAME oculto (GONE) + GPU | CPU | RAM lado a lado em 3 colunas iguais com gráficos expandidos.
     * - Retrato + jogo ativo: pilha vertical FRAME → GPU → CPU → RAM.
     * - Retrato + sem jogo: FRAME oculto (GONE) + GPU / CPU / RAM expandidos igualmente.
     */
    private fun applyGameModeLayout(gameActive: Boolean, force: Boolean) {
        if (!force && lastGameActive == gameActive) return
        lastGameActive = gameActive

        binding.cardFps.root.visibility = if (gameActive) View.VISIBLE else View.GONE
        val gapPx = dp(10)
        val screenH = resources.configuration.screenHeightDp.coerceAtLeast(320)
        val isTablet = resources.configuration.smallestScreenWidthDp >= 600

        if (isLandscape()) {
            if (gameActive) {
                binding.cardsGroup.orientation = LinearLayout.VERTICAL
                setLinearChildParams(binding.cardGpu.root, LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f, 0, gapPx)
                setLinearChildParams(binding.cardCpu.root, LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f, 0, gapPx)
                setLinearChildParams(binding.cardRam.root, LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f, 0, 0)

                // Em paisagem com jogo ativo, oculta sparklines da coluna direita para manter zero rolagem
                binding.cardGpu.sparkGpu.visibility = View.GONE
                binding.cardCpu.sparkCpu.visibility = View.GONE
                binding.cardRam.sparkRam.visibility = View.GONE

                // Escala proporcional equivalente ao clamp() de nyfusion-mobile.html
                val fpsSp = (screenH * 0.22f).coerceIn(64f, if (isTablet) 140f else 92f)
                val heroSp = (screenH * 0.068f).coerceIn(28f, if (isTablet) 56f else 38f)
                binding.cardFps.tvFpsValue.setTextSize(TypedValue.COMPLEX_UNIT_SP, fpsSp)
                setHeroSizeSp(heroSp)
            } else {
                // Sem jogo em paisagem: 3 colunas iguais GPU | CPU | RAM
                binding.cardsGroup.orientation = LinearLayout.HORIZONTAL
                setLinearChildParams(binding.cardGpu.root, 0, LinearLayout.LayoutParams.MATCH_PARENT, 1f, gapPx, 0)
                setLinearChildParams(binding.cardCpu.root, 0, LinearLayout.LayoutParams.MATCH_PARENT, 1f, gapPx, 0)
                setLinearChildParams(binding.cardRam.root, 0, LinearLayout.LayoutParams.MATCH_PARENT, 1f, 0, 0)

                binding.cardGpu.sparkGpu.visibility = View.VISIBLE
                binding.cardCpu.sparkCpu.visibility = View.VISIBLE
                binding.cardRam.sparkRam.visibility = View.VISIBLE

                val heroSp = (screenH * 0.11f).coerceIn(42f, if (isTablet) 84f else 58f)
                setHeroSizeSp(heroSp)
            }
        } else {
            // Modo Retrato: altura do cartão FPS e tamanhos escalam conforme celular vs tablet
            binding.cardsGroup.orientation = LinearLayout.VERTICAL
            binding.cardGpu.sparkGpu.visibility = View.VISIBLE
            binding.cardCpu.sparkCpu.visibility = View.VISIBLE
            binding.cardRam.sparkRam.visibility = View.VISIBLE

            val fpsHeightDp = (screenH * 0.27f).coerceIn(190f, if (isTablet) 340f else 240f).toInt()
            val fpsLp = binding.cardFps.root.layoutParams as? LinearLayout.LayoutParams
            if (fpsLp != null) {
                fpsLp.height = dp(fpsHeightDp)
                binding.cardFps.root.layoutParams = fpsLp
            }

            if (gameActive) {
                val fpsSp = (screenH * 0.11f).coerceIn(58f, if (isTablet) 110f else 78f)
                val heroSp = (screenH * 0.055f).coerceIn(34f, if (isTablet) 58f else 44f)
                binding.cardFps.tvFpsValue.setTextSize(TypedValue.COMPLEX_UNIT_SP, fpsSp)
                setHeroSizeSp(heroSp)
            } else {
                val heroSp = (screenH * 0.075f).coerceIn(44f, if (isTablet) 76f else 56f)
                setHeroSizeSp(heroSp)
            }
        }
    }

    private fun setHeroSizeSp(sp: Float) {
        binding.cardGpu.tvGpuUsage.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        binding.cardCpu.tvCpuUsage.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        binding.cardRam.tvRamUsage.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
    }

    private fun setLinearChildParams(
        view: View,
        width: Int,
        height: Int,
        weight: Float,
        rightMarginPx: Int,
        bottomMarginPx: Int
    ) {
        val lp = LinearLayout.LayoutParams(width, height, weight)
        lp.rightMargin = rightMarginPx
        lp.bottomMargin = bottomMarginPx
        view.layoutParams = lp
    }

    private fun showSettingsDialog() {
        val dlgBinding = DialogDashboardSettingsBinding.inflate(layoutInflater)
        val state = sessionManager.currentState

        val hostInfo = if (state.connectedHost != null && state.connectedPort != null) {
            "${state.connectedHost}:${state.connectedPort}"
        } else {
            "Aguardando conexão"
        }
        val verInfo = state.desktopVersion?.let { " · Desktop v$it" }.orEmpty()
        dlgBinding.tvConnectionMeta.text = "$hostInfo$verInfo · Protocolo v${ProtocolConstants.SUPPORTED_PROTOCOL_VERSION}"

        dlgBinding.swKeepScreenOn.isChecked = appPreferences.keepScreenOn
        dlgBinding.swAmbientAuto.isChecked = appPreferences.ambientModeEnabled
        dlgBinding.swBurnIn.isChecked = appPreferences.burnInProtectionEnabled

        val dialog = AlertDialog.Builder(this)
            .setView(dlgBinding.root)
            .create()

        // Chips de intervalo dinâmicos conforme `intervalsMs` do servidor (§9)
        val intervals = state.availableIntervalsMs.ifEmpty { listOf(500, 750, 1000, 1500, 2000) }
        dlgBinding.intervalChipsRow.removeAllViews()
        for (ms in intervals) {
            val isActive = ms == state.effectiveIntervalMs
            val chip = TextView(this).apply {
                text = DashboardFormatter.formatIntervalLabel(ms)
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(
                    ContextCompat.getColor(
                        this@DashboardActivity,
                        if (isActive) R.color.ny_fps else R.color.ny_text
                    )
                )
                setBackgroundResource(if (isActive) R.drawable.bg_chip_active else R.drawable.bg_chip)
                setPadding(dp(8), dp(6), dp(8), dp(6))
                val lp = LinearLayout.LayoutParams(0, dp(34), 1f)
                lp.rightMargin = dp(6)
                layoutParams = lp
                setOnClickListener {
                    appPreferences.preferredIntervalMs = ms
                    sessionManager.requestInterval(ms)
                    dialog.dismiss()
                }
            }
            dlgBinding.intervalChipsRow.addView(chip)
        }

        // Tela padrão ao abrir o app (Lista de PCs / 1 PC / Multi-PC)
        val startOptions = listOf(
            AppPreferences.START_MODE_LIST to getString(R.string.multi_pc_start_list),
            AppPreferences.START_MODE_SINGLE to getString(R.string.multi_pc_start_single),
            AppPreferences.START_MODE_MULTI to getString(R.string.multi_pc_start_multi)
        )
        val activeStartMode = appPreferences.startScreenMode
        dlgBinding.startModeChipsRow.removeAllViews()
        for ((modeKey, label) in startOptions) {
            val isActive = modeKey == activeStartMode
            val chip = TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(
                    ContextCompat.getColor(
                        this@DashboardActivity,
                        if (isActive) R.color.ny_fps else R.color.ny_text
                    )
                )
                setBackgroundResource(if (isActive) R.drawable.bg_chip_active else R.drawable.bg_chip)
                setPadding(dp(8), dp(6), dp(8), dp(6))
                val lp = LinearLayout.LayoutParams(0, dp(34), 1f)
                lp.rightMargin = dp(6)
                layoutParams = lp
                setOnClickListener {
                    appPreferences.startScreenMode = modeKey
                    dialog.dismiss()
                }
            }
            dlgBinding.startModeChipsRow.addView(chip)
        }

        dlgBinding.swKeepScreenOn.setOnCheckedChangeListener { _, checked ->
            appPreferences.keepScreenOn = checked
            applyKeepScreenOn()
        }
        dlgBinding.swAmbientAuto.setOnCheckedChangeListener { _, checked ->
            appPreferences.ambientModeEnabled = checked
        }
        dlgBinding.swBurnIn.setOnCheckedChangeListener { _, checked ->
            appPreferences.burnInProtectionEnabled = checked
        }
        dlgBinding.btnEnterAmbient.setOnClickListener {
            dialog.dismiss()
            setAmbientMode(true)
        }
        dlgBinding.btnSwitchPc.setOnClickListener {
            dialog.dismiss()
            startActivity(MainActivity.createListIntent(this))
            finish()
        }
        dlgBinding.btnUnpairPc.setOnClickListener {
            dialog.dismiss()
            confirmUnpair()
        }

        dialog.show()
    }

    private fun confirmUnpair() {
        val pcName = sessionManager.currentState.pcName.ifBlank { "este PC" }
        AlertDialog.Builder(this)
            .setTitle("Esquecer $pcName?")
            .setMessage("O token será revogado no PC e removido deste aparelho. Você precisará parear novamente.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Esquecer") { _, _ ->
                sessionManager.unpairCurrentPc()
            }
            .show()
    }

    private fun setAmbientMode(enabled: Boolean) {
        ambientVisible = enabled
        if (enabled) {
            binding.ambient.tvAmbientClock.text = clockFormat.format(Date())
            binding.ambient.ambientOverlay.alpha = 0f
            binding.ambient.ambientOverlay.visibility = View.VISIBLE
            binding.ambient.ambientOverlay.animate().alpha(1f).setDuration(600).start()
        } else {
            binding.ambient.ambientOverlay.animate()
                .alpha(0f)
                .setDuration(300)
                .withEndAction { binding.ambient.ambientOverlay.visibility = View.GONE }
                .start()
        }
    }

    /**
     * Mantém a tela ligada (`FLAG_KEEP_SCREEN_ON`) enquanto a sessão estiver conectada ou em
     * reconexão automática ativa (impedindo suspensão do tablet dentro do gabinete durante
     * reinícios do PC) e limpa a flag em estados terminais ou se desativado pelo usuário.
     */
    private fun applyKeepScreenOn(status: ConnectionStatus = sessionManager.currentState.status) {
        val isActiveSession = status == ConnectionStatus.CONNECTING ||
            status == ConnectionStatus.AUTHENTICATING ||
            status == ConnectionStatus.ONLINE ||
            status == ConnectionStatus.STALE ||
            status == ConnectionStatus.RECONNECTING
        if (appPreferences.keepScreenOn && isActiveSession) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun startMdnsFallback(expectedServerId: String?) {
        if (expectedServerId.isNullOrBlank() || mdnsFallbackClient != null) return
        mdnsFallbackClient = MdnsDiscoveryClient(this) { devices ->
            val match = devices.firstOrNull { it.serverId == expectedServerId }
            if (match != null) {
                sessionManager.updateDiscoveredEndpoint(
                    serverId = match.serverId,
                    hosts = match.hosts,
                    port = match.port,
                    path = match.path,
                    discoveredName = match.name
                )
            }
        }.also { it.start() }
    }

    private fun stopMdnsFallback() {
        mdnsFallbackClient?.stop()
        mdnsFallbackClient = null
    }

    @Suppress("DEPRECATION")
    private fun registerWifiReceiver() {
        if (wifiReceiverRegistered) return
        try {
            val filter = IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // CONNECTIVITY_ACTION é broadcast protegido do sistema; exige RECEIVER_EXPORTED na API 33+
                ContextCompat.registerReceiver(
                    this,
                    connectivityReceiver,
                    filter,
                    ContextCompat.RECEIVER_EXPORTED
                )
            } else {
                // Na API < 33, ContextCompat.RECEIVER_NOT_EXPORTED bloquearia o sistema de entregar o broadcast
                registerReceiver(connectivityReceiver, filter)
            }
            wifiReceiverRegistered = true
        } catch (_: Exception) {
            // ignora restrição de plataforma
        }
    }

    private fun unregisterWifiReceiver() {
        if (!wifiReceiverRegistered) return
        try {
            unregisterReceiver(connectivityReceiver)
        } catch (_: Exception) {
            // ignora
        }
        wifiReceiverRegistered = false
    }

    private fun bindOptionalPill(view: TextView, value: String) {
        if (value.isBlank()) {
            view.visibility = View.GONE
        } else {
            view.text = value
            view.visibility = View.VISIBLE
        }
    }

    private fun bindNullableMetric(
        container: View,
        valueView: TextView,
        value: Double?,
        formatter: (Double) -> String
    ) {
        if (value == null || !value.isFinite()) {
            container.visibility = View.GONE
        } else {
            container.visibility = View.VISIBLE
            valueView.text = formatter(value)
        }
    }

    private fun colorForThermal(level: ThermalLevel): Int = ContextCompat.getColor(
        this,
        when (level) {
            ThermalLevel.CRITICAL -> R.color.ny_crit
            ThermalLevel.HOT -> R.color.ny_warn
            ThermalLevel.NORMAL -> R.color.ny_text
        }
    )

    private fun resolvePreferredInterval(savedIntervalMs: Int?): Int? =
        savedIntervalMs ?: if (appPreferences.batterySaverInterval) 2000 else appPreferences.preferredIntervalMs

    private fun isLandscape(): Boolean =
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun resolveVersionName(): String = try {
        val pm = packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Api33PackageInfoHelper.getPackageInfo(pm, packageName)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, 0)
        }
        info.versionName ?: "1.0"
    } catch (_: Exception) {
        "1.0"
    }

    companion object {
        private const val LEASE_OWNER_ID = "single_pc_dashboard"
        private const val AMBIENT_IDLE_TIMEOUT_MS = 120_000L
        private const val BURN_IN_SHIFT_INTERVAL_MS = 60_000L
        private const val STATE_SERVER_ID = "state_server_id"

        private const val EXTRA_MODE = "extra_mode"
        private const val MODE_SAVED = "saved"
        private const val MODE_PAIR_CODE = "pair_code"
        private const val MODE_PAIR_PIN = "pair_pin"

        private const val EXTRA_SERVER_ID = "extra_server_id"
        private const val EXTRA_HOSTS = "extra_hosts"
        private const val EXTRA_PORT = "extra_port"
        private const val EXTRA_PATH = "extra_path"
        private const val EXTRA_CODE = "extra_code"
        private const val EXTRA_PIN = "extra_pin"
        private const val EXTRA_PC_NAME = "extra_pc_name"
        private const val EXTRA_DEVICE_NAME = "extra_device_name"

        fun createSavedPcIntent(context: Context, serverId: String): Intent =
            Intent(context, DashboardActivity::class.java)
                .putExtra(EXTRA_MODE, MODE_SAVED)
                .putExtra(EXTRA_SERVER_ID, serverId)

        fun createPairCodeIntent(
            context: Context,
            hosts: List<String>,
            port: Int,
            path: String,
            serverId: String,
            code: String,
            pcName: String,
            deviceName: String
        ): Intent = Intent(context, DashboardActivity::class.java)
            .putExtra(EXTRA_MODE, MODE_PAIR_CODE)
            .putStringArrayListExtra(EXTRA_HOSTS, ArrayList(hosts))
            .putExtra(EXTRA_PORT, port)
            .putExtra(EXTRA_PATH, path)
            .putExtra(EXTRA_SERVER_ID, serverId)
            .putExtra(EXTRA_CODE, code)
            .putExtra(EXTRA_PC_NAME, pcName)
            .putExtra(EXTRA_DEVICE_NAME, deviceName)

        fun createPairPinIntent(
            context: Context,
            hosts: List<String>,
            port: Int,
            path: String,
            expectedServerId: String?,
            pin: String,
            pcName: String,
            deviceName: String
        ): Intent = Intent(context, DashboardActivity::class.java)
            .putExtra(EXTRA_MODE, MODE_PAIR_PIN)
            .putStringArrayListExtra(EXTRA_HOSTS, ArrayList(hosts))
            .putExtra(EXTRA_PORT, port)
            .putExtra(EXTRA_PATH, path)
            .putExtra(EXTRA_SERVER_ID, expectedServerId)
            .putExtra(EXTRA_PIN, pin)
            .putExtra(EXTRA_PC_NAME, pcName)
            .putExtra(EXTRA_DEVICE_NAME, deviceName)
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object Api33PackageInfoHelper {
    fun getPackageInfo(
        pm: android.content.pm.PackageManager,
        packageName: String
    ): android.content.pm.PackageInfo =
        pm.getPackageInfo(packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
}
