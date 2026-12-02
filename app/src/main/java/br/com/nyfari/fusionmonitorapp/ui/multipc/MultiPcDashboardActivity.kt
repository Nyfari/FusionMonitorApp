package br.com.nyfari.fusionmonitorapp.ui.multipc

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
import br.com.nyfari.fusionmonitorapp.databinding.ActivityMultiPcBinding
import br.com.nyfari.fusionmonitorapp.databinding.DialogMultiPcSettingsBinding
import br.com.nyfari.fusionmonitorapp.databinding.ViewMultiPcAmbientCardBinding
import br.com.nyfari.fusionmonitorapp.databinding.ViewMultiPcCardBinding
import br.com.nyfari.fusionmonitorapp.discovery.MdnsDiscoveryClient
import br.com.nyfari.fusionmonitorapp.history.MetricSeries
import br.com.nyfari.fusionmonitorapp.history.MetricsHistoryBuffer
import br.com.nyfari.fusionmonitorapp.protocol.MetricsSnapshot
import br.com.nyfari.fusionmonitorapp.protocol.ProtocolConstants
import br.com.nyfari.fusionmonitorapp.session.ConnectionStatus
import br.com.nyfari.fusionmonitorapp.session.MultiPcSessionPool
import br.com.nyfari.fusionmonitorapp.session.MultiSessionObserver
import br.com.nyfari.fusionmonitorapp.session.SessionRegistry
import br.com.nyfari.fusionmonitorapp.session.SessionState
import br.com.nyfari.fusionmonitorapp.storage.AndroidCredentialStore
import br.com.nyfari.fusionmonitorapp.storage.AppPreferences
import br.com.nyfari.fusionmonitorapp.storage.SavedPc
import br.com.nyfari.fusionmonitorapp.ui.common.AppFonts
import br.com.nyfari.fusionmonitorapp.ui.common.WindowInsetsHelper
import br.com.nyfari.fusionmonitorapp.ui.dashboard.DashboardActivity
import br.com.nyfari.fusionmonitorapp.ui.dashboard.DashboardFormatter
import br.com.nyfari.fusionmonitorapp.ui.dashboard.ThermalLevel
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Tela de monitoramento simultâneo de até 3 computadores pareados (Retrato: 1 linha por PC;
 * Paisagem: 1 coluna por PC), fiel ao protótipo `nyfusion-mobile.html`.
 *
 * Garantias operacionais:
 * - Cada PC usa sua própria conexão independente no [MultiPcSessionPool], sem derrubar sessões
 *   existentes ao abrir a tela ou girar o aparelho.
 * - Atualizações de UI acontecem em lote (coalescidas em janela curta) sem recriar views.
 * - Nenhum dado fictício: campos ausentes do protocolo desktop são ocultados; offline mostra `—`.
 * - Mantém a tela acesa (`FLAG_KEEP_SCREEN_ON`) e aplica deslocamento anti burn-in de `±2px/min`.
 */
class MultiPcDashboardActivity : AppCompatActivity(), MultiSessionObserver {

    private lateinit var binding: ActivityMultiPcBinding
    private lateinit var credentialStore: AndroidCredentialStore
    private lateinit var appPreferences: AppPreferences
    private lateinit var sessionPool: MultiPcSessionPool
    private lateinit var slotBindings: List<ViewMultiPcCardBinding>
    private lateinit var ambientSlotBindings: List<ViewMultiPcAmbientCardBinding>

    private var mdnsClient: MdnsDiscoveryClient? = null
    private var wifiReceiverRegistered: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dirtyServerIds = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val batchScheduled = AtomicBoolean(false)

    // Buffers reutilizáveis para atualizar SparklineView sem alocações por frame
    private val sparkTimestamps = LongArray(MetricsHistoryBuffer.DEFAULT_CAPACITY)
    private val sparkValues = FloatArray(MetricsHistoryBuffer.DEFAULT_CAPACITY)

    private var savedPcs: List<SavedPc> = emptyList()
    private var visiblePcs: List<SavedPc> = emptyList()
    private var currentSlotIds: List<String> = emptyList()
    private var lastCardModes = arrayOfNulls<MultiPcCardMode>(MultiPcLogic.MAX_VISIBLE_PCS)
    private var burnInStep: Int = 0
    private var ambientVisible: Boolean = false
    private var noGameSinceMs: Long = 0L

    private val flushBatchRunnable = Runnable {
        batchScheduled.set(false)
        if (!isFinishing) {
            flushDirtyUpdates()
        }
    }

    private val ambientClockTick = object : Runnable {
        override fun run() {
            if (!isFinishing) {
                if (ambientVisible) {
                    binding.ambient.tvAmbientClock.text = clockFormat.format(Date())
                } else if (
                    appPreferences.ambientModeEnabled &&
                    noGameSinceMs > 0L &&
                    System.currentTimeMillis() - noGameSinceMs >= AMBIENT_IDLE_TIMEOUT_MS &&
                    MultiPcLogic.isIdleForAmbient(visiblePcs, sessionPool.snapshotStates())
                ) {
                    setAmbientMode(true)
                }
                mainHandler.postDelayed(this, AMBIENT_CLOCK_TICK_MS)
            }
        }
    }

    private val offlineAgeTick = object : Runnable {
        override fun run() {
            if (!isFinishing) {
                refreshOfflineAgeLabels()
                mainHandler.postDelayed(this, OFFLINE_AGE_TICK_MS)
            }
        }
    }

    private val burnInTick = object : Runnable {
        override fun run() {
            if (!isFinishing) {
                if (appPreferences.burnInProtectionEnabled) {
                    burnInStep++
                    val dx = ((burnInStep % 3) - 1) * 2f
                    val dy = (((burnInStep shr 1) % 3) - 1) * 2f
                    binding.multiContent.animate()
                        .translationX(dx)
                        .translationY(dy)
                        .setDuration(1500L)
                        .start()
                    binding.ambient.ambientInner.animate()
                        .translationX(dx)
                        .translationY(dy)
                        .setDuration(1500L)
                        .start()
                } else {
                    binding.multiContent.translationX = 0f
                    binding.multiContent.translationY = 0f
                    binding.ambient.ambientInner.translationX = 0f
                    binding.ambient.ambientInner.translationY = 0f
                }
                mainHandler.postDelayed(this, BURN_IN_SHIFT_INTERVAL_MS)
            }
        }
    }

    private val connectivityReceiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context?, intent: Intent?) {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val activeNet = cm.activeNetworkInfo
            if (activeNet != null && activeNet.isConnected) {
                sessionPool.reconnectOfflineNow()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowInsetsHelper.enableImmersiveFullscreen(this)
        binding = ActivityMultiPcBinding.inflate(layoutInflater)
        setContentView(binding.root)
        WindowInsetsHelper.applySystemBarPadding(binding.multiContent)
        WindowInsetsHelper.applySystemBarPadding(binding.ambient.ambientInner)

        credentialStore = AndroidCredentialStore(this)
        appPreferences = AppPreferences(this)
        sessionPool = SessionRegistry.obtainPool(this, resolveVersionName())
        slotBindings = listOf(binding.cardSlot1, binding.cardSlot2, binding.cardSlot3)
        ambientSlotBindings = listOf(
            binding.ambient.ambientSlot1,
            binding.ambient.ambientSlot2,
            binding.ambient.ambientSlot3
        )

        configureFontsAndStyles()
        configureListeners()
        applyAmbientResponsiveLayout()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (savedInstanceState?.getBoolean(STATE_AMBIENT_VISIBLE, false) == true) {
            setAmbientMode(enabled = true, animate = false)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_AMBIENT_VISIBLE, ambientVisible)
    }

    override fun onStart() {
        super.onStart()
        sessionPool.acquireLease(LEASE_OWNER_ID)
        savedPcs = credentialStore.getAll()

        if (savedPcs.isNotEmpty()) {
            // Sincroniza conexões independentes sem derrubar nenhuma sessão já aberta
            val monitored = resolveMonitoredPoolPcs(savedPcs)
            sessionPool.syncMonitoredPcs(monitored) { pc ->
                pc.preferredIntervalMs ?: appPreferences.preferredIntervalMs
            }
        }

        sessionPool.addObserver(this)
        registerWifiReceiver()
        startMdnsListener()
        renderFullGrid()

        mainHandler.post(ambientClockTick)
        mainHandler.postDelayed(offlineAgeTick, OFFLINE_AGE_TICK_MS)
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
        mainHandler.removeCallbacks(flushBatchRunnable)
        mainHandler.removeCallbacks(ambientClockTick)
        mainHandler.removeCallbacks(offlineAgeTick)
        mainHandler.removeCallbacks(burnInTick)
        batchScheduled.set(false)
        dirtyServerIds.clear()

        unregisterWifiReceiver()
        stopMdnsListener()
        sessionPool.removeObserver(this)

        // Em rotação de tela, mantém o lease e todas as conexões WebSocket vivas
        if (!isChangingConfigurations) {
            sessionPool.releaseLease(LEASE_OWNER_ID)
        }
        super.onStop()
    }

    override fun onSessionStateChanged(serverId: String, state: SessionState) {
        enqueueDirtyUpdate(serverId)
    }

    override fun onSessionSnapshotReceived(serverId: String, snapshot: MetricsSnapshot) {
        enqueueDirtyUpdate(serverId)
    }

    private fun enqueueDirtyUpdate(serverId: String) {
        dirtyServerIds.add(serverId)
        if (batchScheduled.compareAndSet(false, true)) {
            mainHandler.postDelayed(flushBatchRunnable, UI_BATCH_WINDOW_MS)
        }
    }

    private fun configureFontsAndStyles() {
        AppFonts.applyNumeric(binding.header.tvMultiTitle, bold = true)
        AppFonts.applyText(binding.header.tvMultiCount, weight = 600)
        AppFonts.applyNumeric(binding.header.btnSlotCount, bold = false)
        AppFonts.applyText(binding.tvEmptyMulti, weight = 500)
        AppFonts.applyText(binding.btnBackToList, weight = 700)

        AppFonts.applyNumeric(binding.ambient.tvAmbientClock, bold = true)
        AppFonts.applyText(binding.ambient.tvAmbientHint, weight = 500)

        ambientSlotBindings.forEachIndexed { index, ambientCard ->
            ambientCard.tvAmbientBadge.text = (index + 1).toString()
            AppFonts.applyNumeric(ambientCard.tvAmbientBadge, bold = true)
            AppFonts.applyNumeric(ambientCard.tvAmbientPcName, bold = true)
            AppFonts.applyText(ambientCard.tvAmbientPcStatus, weight = 500)
            AppFonts.applyNumeric(ambientCard.tvAmbientGpuLabel, bold = true)
            AppFonts.applyNumeric(ambientCard.tvAmbientCpuLabel, bold = true)
            AppFonts.applyNumeric(ambientCard.tvAmbientRamLabel, bold = true)
            AppFonts.applyNumeric(ambientCard.tvAmbientGpuUsage, bold = true)
            AppFonts.applyNumeric(ambientCard.tvAmbientCpuUsage, bold = true)
            AppFonts.applyNumeric(ambientCard.tvAmbientRamUsage, bold = true)
            AppFonts.applyText(ambientCard.tvAmbientGpuTemp, weight = 600)
            AppFonts.applyText(ambientCard.tvAmbientCpuTemp, weight = 600)
            AppFonts.applyText(ambientCard.tvAmbientRamUsed, weight = 600)
        }

        val fpsColor = ContextCompat.getColor(this, R.color.ny_fps)
        val gpuColor = ContextCompat.getColor(this, R.color.ny_gpu)
        val cpuColor = ContextCompat.getColor(this, R.color.ny_cpu)
        val ramColor = ContextCompat.getColor(this, R.color.ny_ram)

        slotBindings.forEachIndexed { index, card ->
            card.tvBadgeIndex.text = (index + 1).toString()

            AppFonts.applyNumeric(card.tvBadgeIndex, bold = true)
            AppFonts.applyNumeric(card.tvPcName, bold = true)
            AppFonts.applyText(card.tvPcHardware, weight = 500)
            AppFonts.applyText(card.tvPcStatus, weight = 600)

            AppFonts.applyNumeric(card.tvFpsValue, bold = true)
            AppFonts.applyNumeric(card.tvFpsUnit, bold = false)
            AppFonts.applyNumeric(card.tvFpsLow, bold = false)
            AppFonts.applyText(card.tvFpsLowLabel, weight = 500)
            AppFonts.applyNumeric(card.tvFrameTime, bold = false)
            AppFonts.applyText(card.tvFrameTimeLabel, weight = 500)

            AppFonts.applyNumeric(card.tvGpuLabel, bold = true)
            AppFonts.applyNumeric(card.tvCpuLabel, bold = true)
            AppFonts.applyNumeric(card.tvRamLabel, bold = true)

            AppFonts.applyNumeric(card.tvGpuUsage, bold = true)
            AppFonts.applyNumeric(card.tvCpuUsage, bold = true)
            AppFonts.applyNumeric(card.tvRamUsage, bold = true)

            AppFonts.applyText(card.tvGpuTemp, weight = 600)
            AppFonts.applyText(card.tvCpuTemp, weight = 600)
            AppFonts.applyText(card.tvRamDetail, weight = 600)

            card.sparkFrametime.setAccentColor(fpsColor)
            card.sparkFrametime.setRange(0f, 33f, auto = true)
            card.barGpu.setFillColor(gpuColor)
            card.barCpu.setFillColor(cpuColor)
            card.barRam.setFillColor(ramColor)

            // Escala tipografia e barras conforme altura real do cartão para jamais cortar a RAM
            card.blockMetrics.addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
                val newH = bottom - top
                val oldH = oldBottom - oldTop
                if (newH > 0 && newH != oldH) {
                    applyAdaptiveSizingForMetrics(index, card, newH)
                }
            }
            card.blockFps.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                val newH = bottom - top
                val oldH = oldBottom - oldTop
                if (newH > 0 && newH != oldH) {
                    applyAdaptiveSizingForFps(card, newH)
                }
            }

            card.cardRoot.setOnClickListener {
                val pc = visiblePcs.getOrNull(index) ?: return@setOnClickListener
                showPcDetailDialog(pc, sessionPool.getSession(pc.serverId)?.currentState)
            }
        }
    }

    private fun configureListeners() {
        binding.header.btnSlotCount.setOnClickListener {
            if (savedPcs.isEmpty()) return@setOnClickListener
            val states = sessionPool.snapshotStates()
            val currentSlots = MultiPcLogic.resolveEffectiveSlotCount(
                savedPcs = savedPcs,
                statesByServerId = states,
                manualSlots = appPreferences.multiPcVisibleSlots
            )
            val nextSlots = MultiPcLogic.nextSlotCount(currentSlots, savedPcs.size)
            appPreferences.multiPcVisibleSlots = nextSlots
            renderFullGrid()
        }

        binding.header.btnMultiSettings.setOnClickListener {
            showSettingsDialog()
        }

        binding.btnBackToList.setOnClickListener {
            openPcListActivity()
        }

        binding.ambient.ambientOverlay.setOnClickListener {
            setAmbientMode(enabled = false, animate = true)
            noGameSinceMs = System.currentTimeMillis()
        }
    }

    private fun flushDirtyUpdates() {
        val dirtyCopy = ArrayList<String>(dirtyServerIds)
        dirtyServerIds.clear()
        if (dirtyCopy.isEmpty()) return

        val states = sessionPool.snapshotStates()
        val effectiveSlots = MultiPcLogic.resolveEffectiveSlotCount(
            savedPcs = savedPcs,
            statesByServerId = states,
            manualSlots = appPreferences.multiPcVisibleSlots
        )
        val newVisible = MultiPcLogic.selectVisiblePcs(
            savedPcs = savedPcs,
            statesByServerId = states,
            preferredServerIds = appPreferences.multiPcSelectedServerIds,
            slotCount = effectiveSlots
        )
        val newIds = newVisible.map { it.serverId }
        if (newIds != currentSlotIds) {
            renderFullGrid()
            return
        }

        val displayNames = MultiPcLogic.resolveDisplayNames(visiblePcs, states)
        val nowMs = System.currentTimeMillis()

        // Atualiza somente os cartões afetados em lote (ou todos se houver possível desambiguação de nome)
        for (i in visiblePcs.indices) {
            val pc = visiblePcs[i]
            val card = slotBindings[i]
            val name = displayNames[pc.serverId].orEmpty()
            if (pc.serverId in dirtyCopy || card.tvPcName.text.toString() != name) {
                bindCard(i, card, pc, states[pc.serverId], name, nowMs)
                bindAmbientSlot(ambientSlotBindings[i], pc, states[pc.serverId], name, nowMs)
            }
        }
        updateTopBarSummary(visiblePcs, states)
        evaluateAmbientIdleState(visiblePcs, states)
    }

    private fun renderFullGrid() {
        val states = sessionPool.snapshotStates()
        if (savedPcs.isEmpty()) {
            visiblePcs = emptyList()
            currentSlotIds = emptyList()
            binding.multiGrid.visibility = View.GONE
            binding.emptyStateBox.visibility = View.VISIBLE
            binding.header.btnSlotCount.visibility = View.GONE
            binding.header.statusDotOverall.setBackgroundResource(R.drawable.bg_dot_offline)
            binding.header.tvMultiCount.text = getString(R.string.multi_pc_count_empty)
            for (ambientCard in ambientSlotBindings) {
                ambientCard.ambientPcCardRoot.visibility = View.GONE
            }
            if (ambientVisible) {
                setAmbientMode(enabled = false, animate = false)
            }
            return
        }

        binding.multiGrid.visibility = View.VISIBLE
        binding.emptyStateBox.visibility = View.GONE
        binding.header.btnSlotCount.visibility = View.VISIBLE

        val effectiveSlots = MultiPcLogic.resolveEffectiveSlotCount(
            savedPcs = savedPcs,
            statesByServerId = states,
            manualSlots = appPreferences.multiPcVisibleSlots
        )
        visiblePcs = MultiPcLogic.selectVisiblePcs(
            savedPcs = savedPcs,
            statesByServerId = states,
            preferredServerIds = appPreferences.multiPcSelectedServerIds,
            slotCount = effectiveSlots
        )
        currentSlotIds = visiblePcs.map { it.serverId }
        val displayNames = MultiPcLogic.resolveDisplayNames(visiblePcs, states)
        val nowMs = System.currentTimeMillis()

        for (i in slotBindings.indices) {
            val card = slotBindings[i]
            val ambientCard = ambientSlotBindings[i]
            val pc = visiblePcs.getOrNull(i)
            if (pc == null) {
                card.cardRoot.visibility = View.GONE
                ambientCard.ambientPcCardRoot.visibility = View.GONE
                lastCardModes[i] = null
            } else {
                val name = displayNames[pc.serverId].orEmpty()
                card.cardRoot.visibility = View.VISIBLE
                ambientCard.ambientPcCardRoot.visibility = View.VISIBLE
                bindCard(i, card, pc, states[pc.serverId], name, nowMs)
                bindAmbientSlot(ambientCard, pc, states[pc.serverId], name, nowMs)
            }
        }

        applyAmbientResponsiveLayout()
        updateTopBarSummary(visiblePcs, states)
        evaluateAmbientIdleState(visiblePcs, states)
    }

    private fun updateTopBarSummary(pcs: List<SavedPc>, states: Map<String, SessionState>) {
        val counts = MultiPcLogic.countVisibleStatuses(pcs, states)
        binding.header.statusDotOverall.setBackgroundResource(
            if (counts.onlineCount > 0) R.drawable.bg_dot_online else R.drawable.bg_dot_offline
        )

        binding.header.tvMultiCount.text = when {
            pcs.isEmpty() -> getString(R.string.multi_pc_count_empty)
            counts.onlineCount > 0 && counts.offlineCount > 0 ->
                getString(R.string.multi_pc_count_online_offline, counts.onlineCount, counts.offlineCount)
            counts.onlineCount > 0 ->
                getString(R.string.multi_pc_count_online_only, counts.onlineCount)
            else ->
                getString(R.string.multi_pc_count_offline_only, counts.offlineCount)
        }

        val shown = pcs.size
        binding.header.btnSlotCount.text = if (shown == 1) {
            getString(R.string.multi_pc_chip_single)
        } else {
            getString(R.string.multi_pc_chip_plural, shown)
        }
    }

    private fun bindCard(
        slotIndex: Int,
        card: ViewMultiPcCardBinding,
        pc: SavedPc,
        state: SessionState?,
        displayName: String,
        nowMs: Long
    ) {
        val mode = MultiPcLogic.resolveCardMode(state)
        val modeChanged = lastCardModes[slotIndex] != mode
        lastCardModes[slotIndex] = mode

        card.tvPcName.text = displayName

        val snap = state?.latestSnapshot
        val hardwareLine = if (mode == MultiPcCardMode.ONLINE_GAMING || mode == MultiPcCardMode.ONLINE_IDLE) {
            MultiPcLogic.formatHardwareLine(snap)
        } else {
            MultiPcLogic.formatHardwareLine(snap)
        }
        if (hardwareLine.isNullOrBlank()) {
            card.tvPcHardware.visibility = View.GONE
        } else {
            card.tvPcHardware.text = hardwareLine
            card.tvPcHardware.visibility = View.VISIBLE
        }

        val isOfflineVisual = mode == MultiPcCardMode.OFFLINE || mode == MultiPcCardMode.RECONNECTING
        card.cardRoot.alpha = if (isOfflineVisual) OFFLINE_CARD_ALPHA else 1.0f

        when (mode) {
            MultiPcCardMode.ONLINE_GAMING -> {
                card.viewStatusDot.setBackgroundResource(R.drawable.bg_dot_online)
                val gameProcess = snap?.frame?.process?.trim().orEmpty()
                if (gameProcess.isNotEmpty()) {
                    card.tvPcStatus.text = gameProcess
                    card.tvPcStatus.visibility = View.VISIBLE
                } else {
                    card.tvPcStatus.visibility = View.GONE
                }
            }

            MultiPcCardMode.ONLINE_IDLE -> {
                card.viewStatusDot.setBackgroundResource(R.drawable.bg_dot_idle)
                card.tvPcStatus.text = getString(R.string.multi_pc_status_no_game)
                card.tvPcStatus.visibility = View.VISIBLE
            }

            MultiPcCardMode.RECONNECTING -> {
                card.viewStatusDot.setBackgroundResource(R.drawable.bg_dot_offline)
                card.tvPcStatus.text = getString(R.string.multi_pc_status_reconnecting)
                card.tvPcStatus.visibility = View.VISIBLE
            }

            MultiPcCardMode.OFFLINE -> {
                card.viewStatusDot.setBackgroundResource(R.drawable.bg_dot_offline)
                card.tvPcStatus.text = formatOfflineStatus(state?.lastMessageAtMs ?: pc.lastConnectedAtMs.takeIf { it > 0L }, nowMs)
                card.tvPcStatus.visibility = View.VISIBLE
            }
        }

        val showFpsBlock = mode == MultiPcCardMode.ONLINE_GAMING && snap != null
        card.blockFps.visibility = if (showFpsBlock) View.VISIBLE else View.GONE
        card.fpsDivider.visibility = if (showFpsBlock && isLandscape()) View.VISIBLE else View.GONE

        if (isOfflineVisual || snap == null || !snap.hardwareValid) {
            renderOfflineMetrics(card)
        } else {
            if (showFpsBlock) {
                renderFpsBlock(card, pc.serverId, snap)
            }
            renderLiveMetrics(card, snap)
        }

        if (modeChanged) {
            val h = card.blockMetrics.height
            if (h > 0) {
                applyAdaptiveSizingForMetrics(slotIndex, card, h)
            }
            val fpsH = card.blockFps.height
            if (showFpsBlock && fpsH > 0) {
                applyAdaptiveSizingForFps(card, fpsH)
            }
        }
    }

    private fun renderFpsBlock(card: ViewMultiPcCardBinding, serverId: String, snap: MetricsSnapshot) {
        val frame = snap.frame
        if (frame.fps != null && frame.fps.isFinite()) {
            card.tvFpsValue.text = DashboardFormatter.formatInteger(frame.fps)
            card.tvFpsValue.visibility = View.VISIBLE
            card.tvFpsUnit.visibility = View.VISIBLE
        } else {
            card.tvFpsValue.visibility = View.GONE
            card.tvFpsUnit.visibility = View.GONE
        }

        val compactPortrait = !isLandscape() && resources.configuration.screenWidthDp < 480
        val low = frame.onePercentLowFps
        if (!compactPortrait && low != null && low.isFinite()) {
            card.boxFpsLow.visibility = View.VISIBLE
            card.tvFpsLow.text = DashboardFormatter.formatInteger(low)
        } else {
            card.boxFpsLow.visibility = View.GONE
        }

        val ft = frame.frameTimeMs
        if (!compactPortrait && ft != null && ft.isFinite()) {
            card.boxFrameTime.visibility = View.VISIBLE
            card.tvFrameTime.text = getString(R.string.multi_pc_unit_ms, DashboardFormatter.formatOneDecimal(ft))
        } else {
            card.boxFrameTime.visibility = View.GONE
        }

        val history = sessionPool.getHistoryBuffer(serverId)
        if (history != null) {
            val count = history.copySeriesInto(MetricSeries.FRAME_TIME_MS, sparkTimestamps, sparkValues)
            card.sparkFrametime.setData(sparkValues, count)
        } else {
            card.sparkFrametime.clear()
        }
    }

    private fun renderLiveMetrics(card: ViewMultiPcCardBinding, snap: MetricsSnapshot) {
        val compactPortrait = !isLandscape() && resources.configuration.screenWidthDp < 480

        // GPU
        val gpuUsage = snap.gpu.usage
        if (gpuUsage != null && gpuUsage.isFinite()) {
            card.tvGpuUsage.visibility = View.VISIBLE
            card.tvGpuUsage.text = "${gpuUsage.roundToInt()}%"
            card.barGpu.visibility = View.VISIBLE
            card.barGpu.setProgressPercent(gpuUsage)
        } else {
            card.tvGpuUsage.visibility = View.GONE
            card.barGpu.visibility = View.GONE
        }
        bindTemperature(card.tvGpuTemp, if (compactPortrait) null else snap.gpu.tempC)

        // CPU
        val cpuUsage = snap.cpu.usage
        if (cpuUsage.isFinite()) {
            card.tvCpuUsage.visibility = View.VISIBLE
            card.tvCpuUsage.text = "${cpuUsage.roundToInt()}%"
            card.barCpu.visibility = View.VISIBLE
            card.barCpu.setProgressPercent(cpuUsage)
        } else {
            card.tvCpuUsage.visibility = View.GONE
            card.barCpu.visibility = View.GONE
        }
        val cpuTemp = snap.cpu.tempC ?: snap.cpu.pkgTempC
        bindTemperature(card.tvCpuTemp, if (compactPortrait) null else cpuTemp)

        // RAM
        val mem = snap.memory
        if (mem.usage.isFinite() && mem.totalBytes > 0L) {
            card.tvRamUsage.visibility = View.VISIBLE
            card.tvRamUsage.text = "${mem.usage.roundToInt()}%"
            card.barRam.visibility = View.VISIBLE
            card.barRam.setProgressPercent(mem.usage)
            if (!compactPortrait) {
                card.tvRamDetail.visibility = View.VISIBLE
                card.tvRamDetail.text = DashboardFormatter.formatRamSummary(mem.usedBytes, mem.totalBytes)
            } else {
                card.tvRamDetail.visibility = View.GONE
            }
        } else {
            card.tvRamUsage.visibility = View.GONE
            card.barRam.visibility = View.GONE
            card.tvRamDetail.visibility = View.GONE
        }
    }

    private fun renderOfflineMetrics(card: ViewMultiPcCardBinding) {
        val dash = getString(R.string.multi_pc_value_dash)

        card.tvGpuUsage.visibility = View.VISIBLE
        card.tvGpuUsage.text = dash
        card.tvGpuTemp.visibility = View.GONE
        card.barGpu.visibility = View.VISIBLE
        card.barGpu.setProgressPercent(0.0)

        card.tvCpuUsage.visibility = View.VISIBLE
        card.tvCpuUsage.text = dash
        card.tvCpuTemp.visibility = View.GONE
        card.barCpu.visibility = View.VISIBLE
        card.barCpu.setProgressPercent(0.0)

        card.tvRamUsage.visibility = View.VISIBLE
        card.tvRamUsage.text = dash
        card.tvRamDetail.visibility = View.GONE
        card.barRam.visibility = View.VISIBLE
        card.barRam.setProgressPercent(0.0)

        card.sparkFrametime.clear()
    }

    private fun bindTemperature(view: TextView, tempC: Double?) {
        if (tempC == null || !tempC.isFinite()) {
            view.visibility = View.GONE
            return
        }
        view.visibility = View.VISIBLE
        view.text = DashboardFormatter.formatTemp(tempC)
        val colorRes = when (DashboardFormatter.thermalLevel(tempC)) {
            ThermalLevel.CRITICAL -> R.color.ny_crit
            ThermalLevel.HOT -> R.color.ny_warn
            ThermalLevel.NORMAL -> R.color.ny_muted
        }
        view.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    private fun formatOfflineStatus(lastSeenMs: Long?, nowMs: Long): String {
        val mins = MultiPcLogic.elapsedOfflineMinutes(lastSeenMs, nowMs)
        return when {
            mins == null || mins < 1L -> getString(R.string.multi_pc_status_offline)
            mins >= 60L -> getString(R.string.multi_pc_status_offline_hours, mins / 60L)
            else -> getString(R.string.multi_pc_status_offline_mins, mins)
        }
    }

    private fun refreshOfflineAgeLabels() {
        val states = sessionPool.snapshotStates()
        val nowMs = System.currentTimeMillis()
        for (i in visiblePcs.indices) {
            val pc = visiblePcs[i]
            val state = states[pc.serverId]
            if (MultiPcLogic.resolveCardMode(state) == MultiPcCardMode.OFFLINE) {
                val lastSeen = state?.lastMessageAtMs ?: pc.lastConnectedAtMs.takeIf { it > 0L }
                val label = formatOfflineStatus(lastSeen, nowMs)
                slotBindings[i].tvPcStatus.text = label
                ambientSlotBindings[i].tvAmbientPcStatus.text = label
            }
        }
    }

    private fun bindAmbientSlot(
        card: ViewMultiPcAmbientCardBinding,
        pc: SavedPc,
        state: SessionState?,
        displayName: String,
        nowMs: Long
    ) {
        val mode = MultiPcLogic.resolveCardMode(state)
        val snap = state?.latestSnapshot
        val dash = getString(R.string.multi_pc_value_dash)

        card.tvAmbientPcName.text = displayName

        val isOfflineVisual = mode == MultiPcCardMode.OFFLINE || mode == MultiPcCardMode.RECONNECTING
        card.ambientPcCardRoot.alpha = if (isOfflineVisual) OFFLINE_CARD_ALPHA else 1.0f

        when (mode) {
            MultiPcCardMode.ONLINE_GAMING -> {
                card.viewAmbientDot.setBackgroundResource(R.drawable.bg_dot_online)
                val game = snap?.frame?.process?.trim().orEmpty()
                if (game.isNotEmpty()) {
                    card.tvAmbientPcStatus.text = game
                    card.tvAmbientPcStatus.visibility = View.VISIBLE
                } else {
                    card.tvAmbientPcStatus.visibility = View.GONE
                }
            }

            MultiPcCardMode.ONLINE_IDLE -> {
                card.viewAmbientDot.setBackgroundResource(R.drawable.bg_dot_idle)
                card.tvAmbientPcStatus.visibility = View.GONE
            }

            MultiPcCardMode.RECONNECTING -> {
                card.viewAmbientDot.setBackgroundResource(R.drawable.bg_dot_offline)
                card.tvAmbientPcStatus.text = getString(R.string.multi_pc_status_reconnecting)
                card.tvAmbientPcStatus.visibility = View.VISIBLE
            }

            MultiPcCardMode.OFFLINE -> {
                card.viewAmbientDot.setBackgroundResource(R.drawable.bg_dot_offline)
                val lastSeen = state?.lastMessageAtMs ?: pc.lastConnectedAtMs.takeIf { it > 0L }
                card.tvAmbientPcStatus.text = formatOfflineStatus(lastSeen, nowMs)
                card.tvAmbientPcStatus.visibility = View.VISIBLE
            }
        }

        if (isOfflineVisual || snap == null || !snap.hardwareValid) {
            card.tvAmbientGpuUsage.text = dash
            card.tvAmbientGpuTemp.visibility = View.GONE
            card.tvAmbientCpuUsage.text = dash
            card.tvAmbientCpuTemp.visibility = View.GONE
            card.tvAmbientRamUsage.text = dash
            card.tvAmbientRamUsed.visibility = View.GONE
            return
        }

        // GPU
        val gpuUsage = snap.gpu.usage
        card.tvAmbientGpuUsage.text = if (gpuUsage != null && gpuUsage.isFinite()) "${gpuUsage.roundToInt()}%" else dash
        bindAmbientTemperature(card.tvAmbientGpuTemp, snap.gpu.tempC)

        // CPU
        card.tvAmbientCpuUsage.text = if (snap.cpu.usage.isFinite()) "${snap.cpu.usage.roundToInt()}%" else dash
        bindAmbientTemperature(card.tvAmbientCpuTemp, snap.cpu.tempC ?: snap.cpu.pkgTempC)

        // RAM
        val mem = snap.memory
        if (mem.totalBytes > 0L && mem.usage.isFinite()) {
            card.tvAmbientRamUsage.text = "${mem.usage.roundToInt()}%"
            card.tvAmbientRamUsed.text = DashboardFormatter.formatGibFromBytes(mem.usedBytes)
            card.tvAmbientRamUsed.visibility = View.VISIBLE
        } else {
            card.tvAmbientRamUsage.text = dash
            card.tvAmbientRamUsed.visibility = View.GONE
        }
    }

    private fun bindAmbientTemperature(view: TextView, tempC: Double?) {
        if (tempC == null || !tempC.isFinite()) {
            view.visibility = View.GONE
            return
        }
        view.visibility = View.VISIBLE
        view.text = DashboardFormatter.formatTemp(tempC)
        val colorRes = when (DashboardFormatter.thermalLevel(tempC)) {
            ThermalLevel.CRITICAL -> R.color.ny_crit
            ThermalLevel.HOT -> R.color.ny_warn
            ThermalLevel.NORMAL -> R.color.ny_ambient_label
        }
        view.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    private fun evaluateAmbientIdleState(pcs: List<SavedPc>, states: Map<String, SessionState>) {
        if (MultiPcLogic.hasAnyActiveGame(pcs, states)) {
            noGameSinceMs = 0L
            if (ambientVisible) {
                setAmbientMode(enabled = false, animate = true)
            }
        } else if (MultiPcLogic.isIdleForAmbient(pcs, states)) {
            if (noGameSinceMs == 0L) {
                noGameSinceMs = System.currentTimeMillis()
            }
        } else {
            noGameSinceMs = 0L
        }
    }

    private fun setAmbientMode(enabled: Boolean, animate: Boolean = true) {
        ambientVisible = enabled
        val overlay = binding.ambient.ambientOverlay
        if (enabled) {
            binding.ambient.tvAmbientClock.text = clockFormat.format(Date())
            if (animate) {
                overlay.alpha = 0f
                overlay.visibility = View.VISIBLE
                overlay.animate().alpha(1f).setDuration(600L).start()
            } else {
                overlay.alpha = 1f
                overlay.visibility = View.VISIBLE
            }
        } else {
            if (animate && overlay.visibility == View.VISIBLE) {
                overlay.animate()
                    .alpha(0f)
                    .setDuration(300L)
                    .withEndAction { overlay.visibility = View.GONE }
                    .start()
            } else {
                overlay.visibility = View.GONE
                overlay.alpha = 0f
            }
        }
    }

    /**
     * Adapta a disposição e tipografia do Modo Relógio Multi-PC entre paisagem (cartões lado a lado)
     * e retrato (cartões empilhados), escalando o relógio e as métricas para leitura dentro do gabinete.
     */
    private fun applyAmbientResponsiveLayout() {
        val screenH = resources.configuration.screenHeightDp.coerceAtLeast(320)
        val shownCount = visiblePcs.size.coerceIn(1, MultiPcLogic.MAX_VISIBLE_PCS)
        val container = binding.ambient.ambientPcsContainer

        if (isLandscape()) {
            val gapPx = dp(10)
            container.orientation = LinearLayout.HORIZONTAL
            val clockSp = (screenH * 0.21f).coerceIn(64f, 124f)
            val usageSp = when (shownCount) {
                1 -> (screenH * 0.080f).coerceIn(32f, 56f)
                2 -> (screenH * 0.062f).coerceIn(24f, 40f)
                else -> (screenH * 0.048f).coerceIn(19f, 30f)
            }
            val subSp = (usageSp * 0.54f).coerceIn(11f, 20f)
            val labelSp = (usageSp * 0.44f).coerceIn(10f, 15f)
            val nameSp = if (shownCount == 3) 14f else 16f

            binding.ambient.tvAmbientClock.setTextSize(TypedValue.COMPLEX_UNIT_SP, clockSp)
            ambientSlotBindings.forEachIndexed { idx, card ->
                val isLastShown = idx >= shownCount - 1
                val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                lp.rightMargin = if (isLastShown) 0 else gapPx
                lp.topMargin = 0
                card.ambientPcCardRoot.layoutParams = lp
                applyAmbientCardTextSizes(card, nameSp, labelSp, usageSp, subSp)
            }
        } else {
            val gapPx = dp(8)
            container.orientation = LinearLayout.VERTICAL
            val clockSp = (screenH * 0.105f).coerceIn(52f, 84f)
            val usageSp = when (shownCount) {
                1 -> 34f
                2 -> 26f
                else -> 21f
            }
            val subSp = (usageSp * 0.56f).coerceIn(12f, 18f)
            val labelSp = 11f
            val nameSp = 14f

            binding.ambient.tvAmbientClock.setTextSize(TypedValue.COMPLEX_UNIT_SP, clockSp)
            ambientSlotBindings.forEachIndexed { idx, card ->
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.topMargin = if (idx == 0) 0 else gapPx
                lp.rightMargin = 0
                card.ambientPcCardRoot.layoutParams = lp
                applyAmbientCardTextSizes(card, nameSp, labelSp, usageSp, subSp)
            }
        }
    }

    private fun applyAmbientCardTextSizes(
        card: ViewMultiPcAmbientCardBinding,
        nameSp: Float,
        labelSp: Float,
        usageSp: Float,
        subSp: Float
    ) {
        card.tvAmbientPcName.setTextSize(TypedValue.COMPLEX_UNIT_SP, nameSp)
        card.tvAmbientGpuLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, labelSp)
        card.tvAmbientCpuLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, labelSp)
        card.tvAmbientRamLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, labelSp)
        card.tvAmbientGpuUsage.setTextSize(TypedValue.COMPLEX_UNIT_SP, usageSp)
        card.tvAmbientCpuUsage.setTextSize(TypedValue.COMPLEX_UNIT_SP, usageSp)
        card.tvAmbientRamUsage.setTextSize(TypedValue.COMPLEX_UNIT_SP, usageSp)
        card.tvAmbientGpuTemp.setTextSize(TypedValue.COMPLEX_UNIT_SP, subSp)
        card.tvAmbientCpuTemp.setTextSize(TypedValue.COMPLEX_UNIT_SP, subSp)
        card.tvAmbientRamUsed.setTextSize(TypedValue.COMPLEX_UNIT_SP, subSp)
    }

    /**
     * Ajusta dinamicamente o tamanho dos números e a espessura das barras dentro da altura real
     * disponível em [blockMetrics], garantindo que GPU, CPU e RAM nunca sejam cortadas.
     */
    private fun applyAdaptiveSizingForMetrics(slotIndex: Int, card: ViewMultiPcCardBinding, blockHeightPx: Int) {
        val density = resources.displayMetrics.density
        val rowHeightPx = blockHeightPx / 3f
        val isIdleOrOff = lastCardModes[slotIndex] != MultiPcCardMode.ONLINE_GAMING

        val maxValuePx = (rowHeightPx * if (isIdleOrOff) 0.56f else 0.52f)
            .coerceIn(14f * density, (if (isIdleOrOff) 56f else 38f) * density)
        val labelPx = (rowHeightPx * 0.24f).coerceIn(10f * density, 14f * density)
        val tempPx = (rowHeightPx * 0.22f).coerceIn(10f * density, 13f * density)
        val targetBarPx = if (isIdleOrOff) {
            (rowHeightPx * 0.16f).coerceIn(6f * density, 12f * density)
        } else {
            (rowHeightPx * 0.14f).coerceIn(5f * density, 8f * density)
        }.roundToInt()

        card.tvGpuUsage.setTextSize(TypedValue.COMPLEX_UNIT_PX, maxValuePx)
        card.tvCpuUsage.setTextSize(TypedValue.COMPLEX_UNIT_PX, maxValuePx)
        card.tvRamUsage.setTextSize(TypedValue.COMPLEX_UNIT_PX, maxValuePx)

        card.tvGpuLabel.setTextSize(TypedValue.COMPLEX_UNIT_PX, labelPx)
        card.tvCpuLabel.setTextSize(TypedValue.COMPLEX_UNIT_PX, labelPx)
        card.tvRamLabel.setTextSize(TypedValue.COMPLEX_UNIT_PX, labelPx)

        card.tvGpuTemp.setTextSize(TypedValue.COMPLEX_UNIT_PX, tempPx)
        card.tvCpuTemp.setTextSize(TypedValue.COMPLEX_UNIT_PX, tempPx)
        card.tvRamDetail.setTextSize(TypedValue.COMPLEX_UNIT_PX, tempPx)

        setBarHeightPx(card.barGpu, targetBarPx)
        setBarHeightPx(card.barCpu, targetBarPx)
        setBarHeightPx(card.barRam, targetBarPx)
    }

    private fun applyAdaptiveSizingForFps(card: ViewMultiPcCardBinding, blockFpsHeightPx: Int) {
        val density = resources.displayMetrics.density
        val fpsPx = (blockFpsHeightPx * 0.42f).coerceIn(32f * density, 110f * density)
        val subPx = (fpsPx * 0.34f).coerceIn(13f * density, 28f * density)
        val unitPx = (fpsPx * 0.26f).coerceIn(11f * density, 18f * density)

        card.tvFpsValue.setTextSize(TypedValue.COMPLEX_UNIT_PX, fpsPx)
        card.tvFpsUnit.setTextSize(TypedValue.COMPLEX_UNIT_PX, unitPx)
        card.tvFpsLow.setTextSize(TypedValue.COMPLEX_UNIT_PX, subPx)
        card.tvFrameTime.setTextSize(TypedValue.COMPLEX_UNIT_PX, subPx)
    }

    private fun setBarHeightPx(bar: View, heightPx: Int) {
        val lp = bar.layoutParams ?: return
        if (lp.height != heightPx) {
            lp.height = heightPx
            bar.layoutParams = lp
        }
    }

    /**
     * Exibe o nome completo do PC e detalhes vindos do desktop ao tocar no cartão (regra 5),
     * oferecendo acesso direto ao painel detalhado de 1 PC sem derrubar conexões ativas.
     */
    private fun showPcDetailDialog(pc: SavedPc, state: SessionState?) {
        val fullName = state?.pcName?.trim().orEmpty().ifEmpty { pc.pcName.trim() }
        val snap = state?.latestSnapshot
        val lines = ArrayList<String>()

        val host = state?.connectedHost ?: pc.lastHost
        val port = state?.connectedPort ?: pc.lastPort
        if (host.isNotBlank()) {
            lines.add(getString(R.string.multi_pc_card_detail_address, host, port))
        }

        if (snap != null && snap.hardwareValid) {
            if (snap.gpu.model.isNotBlank()) {
                lines.add("${getString(R.string.multi_pc_label_gpu)}: ${snap.gpu.model}")
            }
            if (snap.gpu.vramTotalMB > 0) {
                val totalGib = snap.gpu.vramTotalMB / 1024.0
                lines.add(
                    getString(
                        R.string.multi_pc_card_detail_vram,
                        "${DashboardFormatter.formatOneDecimal(totalGib)} GiB"
                    )
                )
            }
            if (snap.cpu.name.isNotBlank()) {
                val coresInfo = if (snap.cpu.cores > 0 && snap.cpu.threads > 0) {
                    " (${getString(R.string.multi_pc_card_detail_cpu_cores, snap.cpu.cores, snap.cpu.threads)})"
                } else {
                    ""
                }
                lines.add("${getString(R.string.multi_pc_label_cpu)}: ${snap.cpu.name}$coresInfo")
            }
            if (snap.memory.totalBytes > 0L) {
                lines.add(
                    getString(
                        R.string.multi_pc_card_detail_ram,
                        DashboardFormatter.formatGibFromBytes(snap.memory.totalBytes)
                    )
                )
            }
            if (snap.frame.active && snap.frame.process.isNotBlank()) {
                val extras = listOf(snap.frame.api, snap.frame.presentMode)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                val suffix = if (extras.isNotEmpty()) " ($extras)" else ""
                lines.add("${snap.frame.process}$suffix")
            }
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(fullName)
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton(R.string.multi_pc_card_detail_open_single) { _, _ ->
                appPreferences.lastSinglePcServerId = pc.serverId
                startActivity(DashboardActivity.createSavedPcIntent(this, pc.serverId))
            }
            .setNegativeButton(R.string.multi_pc_card_detail_close, null)

        val mode = MultiPcLogic.resolveCardMode(state)
        if (mode == MultiPcCardMode.OFFLINE || mode == MultiPcCardMode.RECONNECTING) {
            builder.setNeutralButton(R.string.multi_pc_card_detail_reconnect) { _, _ ->
                sessionPool.getSession(pc.serverId)?.reconnectNow()
            }
        }
        builder.show()
    }

    private fun showSettingsDialog() {
        val dlgBinding = DialogMultiPcSettingsBinding.inflate(layoutInflater)
        val states = sessionPool.snapshotStates()
        val currentSlots = MultiPcLogic.resolveEffectiveSlotCount(
            savedPcs = savedPcs,
            statesByServerId = states,
            manualSlots = appPreferences.multiPcVisibleSlots
        )

        val dialog = AlertDialog.Builder(this)
            .setView(dlgBinding.root)
            .create()

        // 1. Quantidade de PCs (1, 2, 3)
        dlgBinding.slotChipsRow.removeAllViews()
        val maxSelectable = minOf(MultiPcLogic.MAX_VISIBLE_PCS, savedPcs.size).coerceAtLeast(1)
        for (n in 1..maxSelectable) {
            val isActive = n == currentSlots
            val label = if (n == 1) "1 PC" else "$n PCs"
            dlgBinding.slotChipsRow.addView(buildDialogChip(label, isActive) {
                appPreferences.multiPcVisibleSlots = n
                renderFullGrid()
                dialog.dismiss()
            })
        }

        // 2. Taxa de atualização global para as sessões ativas
        val intervals = listOf(500, 750, 1000, 1500, 2000)
        val currentIv = appPreferences.preferredIntervalMs
        dlgBinding.intervalChipsRow.removeAllViews()
        for (ms in intervals) {
            val isActive = ms == currentIv
            dlgBinding.intervalChipsRow.addView(
                buildDialogChip(DashboardFormatter.formatIntervalLabel(ms), isActive) {
                    appPreferences.preferredIntervalMs = ms
                    sessionPool.requestIntervalAll(ms)
                    dialog.dismiss()
                }
            )
        }

        // 3. Tela padrão ao abrir o app
        val startOptions = listOf(
            AppPreferences.START_MODE_LIST to getString(R.string.multi_pc_start_list),
            AppPreferences.START_MODE_SINGLE to getString(R.string.multi_pc_start_single),
            AppPreferences.START_MODE_MULTI to getString(R.string.multi_pc_start_multi)
        )
        val activeStartMode = appPreferences.startScreenMode
        dlgBinding.startModeChipsRow.removeAllViews()
        for ((modeKey, label) in startOptions) {
            dlgBinding.startModeChipsRow.addView(buildDialogChip(label, modeKey == activeStartMode) {
                appPreferences.startScreenMode = modeKey
                dialog.dismiss()
            })
        }

        // 4. Opções de exibição 24/7 (Modo Relógio e Anti burn-in)
        dlgBinding.swAmbientAuto.isChecked = appPreferences.ambientModeEnabled
        dlgBinding.swBurnIn.isChecked = appPreferences.burnInProtectionEnabled
        dlgBinding.swAmbientAuto.setOnCheckedChangeListener { _, checked ->
            appPreferences.ambientModeEnabled = checked
        }
        dlgBinding.swBurnIn.setOnCheckedChangeListener { _, checked ->
            appPreferences.burnInProtectionEnabled = checked
        }
        dlgBinding.btnEnterAmbient.setOnClickListener {
            dialog.dismiss()
            setAmbientMode(enabled = true, animate = true)
        }

        // 5. Seletor manual de quais PCs exibir quando há mais de 3 pareados (ou 2+ para ordenar)
        if (savedPcs.size > 1) {
            dlgBinding.btnSelectPcs.visibility = View.VISIBLE
            dlgBinding.btnSelectPcs.setOnClickListener {
                dialog.dismiss()
                showSelectPcsDialog()
            }
        } else {
            dlgBinding.btnSelectPcs.visibility = View.GONE
        }

        dlgBinding.btnOpenPcList.setOnClickListener {
            dialog.dismiss()
            openPcListActivity()
        }

        dialog.show()
    }

    private fun showSelectPcsDialog() {
        val pcs = savedPcs
        if (pcs.isEmpty()) return
        val states = sessionPool.snapshotStates()
        val displayNames = MultiPcLogic.resolveDisplayNames(pcs, states)
        val labels = Array(pcs.size) { i ->
            val pc = pcs[i]
            displayNames[pc.serverId].orEmpty().ifEmpty { pc.lastHost }
        }
        val currentSelection = appPreferences.multiPcSelectedServerIds.toSet()
        val checked = BooleanArray(pcs.size) { i -> pcs[i].serverId in currentSelection }

        AlertDialog.Builder(this)
            .setTitle(R.string.multi_pc_settings_select_pcs_title)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                if (isChecked && checked.count { it } > MultiPcLogic.MAX_VISIBLE_PCS) {
                    checked[which] = false
                    Toast.makeText(this, R.string.multi_pc_settings_select_pcs_limit, Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton(R.string.multi_pc_settings_select_pcs_auto) { _, _ ->
                appPreferences.multiPcSelectedServerIds = emptyList()
                syncAndRenderAfterSelectionChange()
            }
            .setNegativeButton(R.string.multi_pc_settings_cancel, null)
            .setPositiveButton(R.string.multi_pc_settings_select_pcs_save) { _, _ ->
                val chosen = ArrayList<String>()
                for (i in pcs.indices) {
                    if (checked[i] && chosen.size < MultiPcLogic.MAX_VISIBLE_PCS) {
                        chosen.add(pcs[i].serverId)
                    }
                }
                appPreferences.multiPcSelectedServerIds = chosen
                syncAndRenderAfterSelectionChange()
            }
            .show()
    }

    private fun syncAndRenderAfterSelectionChange() {
        val monitored = resolveMonitoredPoolPcs(savedPcs)
        sessionPool.syncMonitoredPcs(monitored) { pc ->
            pc.preferredIntervalMs ?: appPreferences.preferredIntervalMs
        }
        renderFullGrid()
    }

    /**
     * Determina quais PCs devem manter conexão ativa no pool:
     * - Quando o usuário escolheu PCs manualmente, conecta os escolhidos (até 3).
     * - Caso contrário, mantém até os 3 primeiros pareados (ou todos se <= 6 para detectar
     *   quais 3 estão online, limitado a MAX_PROBED_PCS para preservar recursos na API 17).
     */
    private fun resolveMonitoredPoolPcs(allSaved: List<SavedPc>): List<SavedPc> {
        val preferred = appPreferences.multiPcSelectedServerIds
        if (preferred.isNotEmpty()) {
            val byId = allSaved.associateBy { it.serverId }
            val explicit = preferred.mapNotNull { byId[it] }.take(MultiPcLogic.MAX_VISIBLE_PCS)
            if (explicit.isNotEmpty()) return explicit
        }
        return allSaved.take(MAX_SIMULTANEOUS_POOL_PCS)
    }

    private fun buildDialogChip(label: String, active: Boolean, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(
                ContextCompat.getColor(
                    this@MultiPcDashboardActivity,
                    if (active) R.color.ny_fps else R.color.ny_text
                )
            )
            setBackgroundResource(if (active) R.drawable.bg_chip_active else R.drawable.bg_chip)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            AppFonts.applyNumeric(this, bold = active)
            val lp = LinearLayout.LayoutParams(0, dp(34), 1f)
            lp.rightMargin = dp(6)
            layoutParams = lp
            setOnClickListener { onClick() }
        }
    }

    private fun openPcListActivity() {
        val intent = MainActivity.createListIntent(this)
        startActivity(intent)
        finish()
    }

    private fun startMdnsListener() {
        if (mdnsClient != null || savedPcs.isEmpty()) return
        val savedIds = savedPcs.map { it.serverId }.toSet()
        mdnsClient = MdnsDiscoveryClient(this) { devices ->
            for (device in devices) {
                if (device.serverId in savedIds) {
                    sessionPool.updateDiscoveredEndpoint(
                        serverId = device.serverId,
                        hosts = device.hosts,
                        port = device.port,
                        path = device.path,
                        discoveredName = device.name
                    )
                }
            }
        }.also { it.start() }
    }

    private fun stopMdnsListener() {
        mdnsClient?.stop()
        mdnsClient = null
    }

    @Suppress("DEPRECATION")
    private fun registerWifiReceiver() {
        if (wifiReceiverRegistered) return
        try {
            val filter = IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.registerReceiver(
                    this,
                    connectivityReceiver,
                    filter,
                    ContextCompat.RECEIVER_EXPORTED
                )
            } else {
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

    private fun isLandscape(): Boolean =
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun resolveVersionName(): String = try {
        val pm = packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            MultiPcApi33PackageHelper.getPackageInfo(pm, packageName)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, 0)
        }
        info.versionName ?: "1.0"
    } catch (_: Exception) {
        "1.0"
    }

    companion object {
        private const val LEASE_OWNER_ID = "multi_pc_dashboard"
        private const val STATE_AMBIENT_VISIBLE = "state_ambient_visible"
        private const val UI_BATCH_WINDOW_MS = 48L
        private const val AMBIENT_CLOCK_TICK_MS = 1_000L
        private const val AMBIENT_IDLE_TIMEOUT_MS = 120_000L
        private const val OFFLINE_AGE_TICK_MS = 30_000L
        private const val BURN_IN_SHIFT_INTERVAL_MS = 60_000L
        private const val OFFLINE_CARD_ALPHA = 0.45f
        private const val MAX_SIMULTANEOUS_POOL_PCS = 6

        fun createIntent(context: Context): Intent =
            Intent(context, MultiPcDashboardActivity::class.java)
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object MultiPcApi33PackageHelper {
    fun getPackageInfo(
        pm: android.content.pm.PackageManager,
        packageName: String
    ): android.content.pm.PackageInfo =
        pm.getPackageInfo(packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
}
