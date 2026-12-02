package br.com.nyfari.fusionmonitorapp

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import br.com.nyfari.fusionmonitorapp.databinding.ActivityMainBinding
import br.com.nyfari.fusionmonitorapp.databinding.DialogPairPinBinding
import br.com.nyfari.fusionmonitorapp.databinding.ItemPcCardBinding
import br.com.nyfari.fusionmonitorapp.discovery.DiscoveredPc
import br.com.nyfari.fusionmonitorapp.discovery.MdnsDiscoveryClient
import br.com.nyfari.fusionmonitorapp.protocol.PinSanitizer
import br.com.nyfari.fusionmonitorapp.protocol.ProtocolConstants
import br.com.nyfari.fusionmonitorapp.protocol.QrParseResult
import br.com.nyfari.fusionmonitorapp.protocol.QrPayloadParser
import br.com.nyfari.fusionmonitorapp.session.SessionRegistry
import br.com.nyfari.fusionmonitorapp.storage.AndroidCredentialStore
import br.com.nyfari.fusionmonitorapp.storage.AppPreferences
import br.com.nyfari.fusionmonitorapp.storage.SavedPc
import br.com.nyfari.fusionmonitorapp.transport.LanAddressValidator
import br.com.nyfari.fusionmonitorapp.ui.common.WindowInsetsHelper
import br.com.nyfari.fusionmonitorapp.ui.dashboard.DashboardActivity
import br.com.nyfari.fusionmonitorapp.ui.multipc.MultiPcDashboardActivity
import br.com.nyfari.fusionmonitorapp.ui.pairing.QrScannerActivity

/**
 * Tela inicial "Meus PCs": exibe PCs pareados salvos, descobre instâncias NyFusion Monitor
 * na rede local via mDNS (`_nyfusion._tcp.local.`) e oferece pareamento por QR Code, PIN ou IP manual.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var credentialStore: AndroidCredentialStore
    private lateinit var appPreferences: AppPreferences
    private lateinit var mdnsClient: MdnsDiscoveryClient

    private var discoveredList: List<DiscoveredPc> = emptyList()

    private val qrLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        when (result.resultCode) {
            RESULT_OK -> {
                val rawQr = result.data?.getStringExtra(QrScannerActivity.EXTRA_QR_RAW)
                if (!rawQr.isNullOrBlank()) {
                    handleScannedQr(rawQr)
                }
            }
            QrScannerActivity.RESULT_FALLBACK_PIN -> {
                showPinPairingDialog(discovered = null)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowInsetsHelper.enableImmersiveFullscreen(this)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        WindowInsetsHelper.applySystemBarPadding(binding.main)

        credentialStore = AndroidCredentialStore(this)
        appPreferences = AppPreferences(this)

        if (savedInstanceState == null && !intent.getBooleanExtra(EXTRA_SKIP_AUTO_START, false)) {
            if (tryLaunchDefaultStartScreen()) {
                return
            }
        }

        mdnsClient = MdnsDiscoveryClient(this) { devices ->
            runOnUiThread {
                discoveredList = devices
                renderLists()
            }
        }

        binding.btnRefreshMdns.setOnClickListener {
            binding.tvMdnsStatus.text = "Atualizando…"
            mdnsClient.refresh()
        }
        binding.btnMainSettings.setOnClickListener {
            showStartModeDialog()
        }
        binding.btnOpenMultiPc.setOnClickListener {
            startActivity(MultiPcDashboardActivity.createIntent(this))
        }
        binding.btnScanQr.setOnClickListener {
            qrLauncher.launch(Intent(this, QrScannerActivity::class.java))
        }
        binding.btnManualPin.setOnClickListener {
            showPinPairingDialog(discovered = null)
        }
    }

    override fun onResume() {
        super.onResume()
        WindowInsetsHelper.applyImmersiveSystemUi(this)
        if (::mdnsClient.isInitialized) {
            renderLists()
            mdnsClient.start()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            WindowInsetsHelper.applyImmersiveSystemUi(this)
        }
    }

    override fun onPause() {
        if (::mdnsClient.isInitialized) {
            mdnsClient.stop()
        }
        super.onPause()
    }

    private fun renderLists() {
        val savedPcs = credentialStore.getAll()
        val discoveredById = discoveredList.associateBy { it.serverId }

        binding.emptyWelcomeCard.visibility = if (savedPcs.isEmpty()) View.VISIBLE else View.GONE
        binding.tvSavedHeader.visibility = if (savedPcs.isEmpty()) View.GONE else View.VISIBLE
        binding.btnOpenMultiPc.visibility = if (savedPcs.isNotEmpty()) View.VISIBLE else View.GONE
        if (savedPcs.isNotEmpty()) {
            binding.tvMultiPcActionSub.text = getString(R.string.multi_pc_open_action_sub, savedPcs.size)
        }

        binding.savedPcsContainer.removeAllViews()
        val inflater = LayoutInflater.from(this)

        for (pc in savedPcs) {
            val live = discoveredById[pc.serverId]
            val effectivePc = if (live != null) {
                val mergedHosts = (live.hosts + pc.orderedHosts()).distinct()
                pc.copy(
                    pcName = live.name.ifBlank { pc.pcName },
                    lastHost = live.primaryHost.ifBlank { pc.lastHost },
                    lastPort = live.port,
                    path = live.path,
                    knownHosts = mergedHosts
                )
            } else {
                pc
            }

            val item = ItemPcCardBinding.inflate(inflater, binding.savedPcsContainer, false)
            item.itemTitle.text = effectivePc.pcName
            val statusSuffix = if (live != null) "Disponível na rede" else "Salvo"
            item.itemSubtitle.text = "${effectivePc.lastHost}:${effectivePc.lastPort} · $statusSuffix"
            item.itemAccent.setBackgroundResource(
                if (live != null) R.drawable.bg_accent_gpu else R.drawable.bg_accent_cpu
            )
            item.itemDot.setBackgroundResource(
                if (live != null) R.drawable.bg_dot_online else R.drawable.bg_dot_offline
            )
            item.btnItemPrimary.text = "Conectar"
            item.btnItemPrimary.setOnClickListener {
                if (live != null) {
                    credentialStore.save(effectivePc)
                }
                openDashboardSaved(effectivePc.serverId)
            }
            item.root.setOnClickListener {
                if (live != null) {
                    credentialStore.save(effectivePc)
                }
                openDashboardSaved(effectivePc.serverId)
            }
            item.btnItemSecondary.visibility = View.VISIBLE
            item.btnItemSecondary.text = "Esquecer"
            item.btnItemSecondary.setOnClickListener {
                confirmRemoveSavedPc(effectivePc)
            }
            binding.savedPcsContainer.addView(item.root)
        }

        // Lista de PCs descobertos que ainda não estão pareados
        val savedIds = savedPcs.map { it.serverId }.toSet()
        val unpairedDiscovered = discoveredList.filter { it.serverId !in savedIds }

        binding.tvMdnsStatus.text = when {
            discoveredList.isEmpty() -> "Procurando…"
            discoveredList.size == 1 -> "1 PC na rede"
            else -> "${discoveredList.size} PCs na rede"
        }

        binding.discoveredPcsContainer.removeAllViews()
        binding.tvNoDiscovered.visibility = if (unpairedDiscovered.isEmpty()) View.VISIBLE else View.GONE

        for (pc in unpairedDiscovered) {
            val item = ItemPcCardBinding.inflate(inflater, binding.discoveredPcsContainer, false)
            item.itemTitle.text = pc.name
            val protoNote = if (pc.protocolVersion > ProtocolConstants.SUPPORTED_PROTOCOL_VERSION) {
                " · Atualize o app (v${pc.protocolVersion})"
            } else {
                ""
            }
            item.itemSubtitle.text = "${pc.primaryHost}:${pc.port}$protoNote"
            item.itemAccent.setBackgroundResource(R.drawable.bg_accent_fps)
            item.itemDot.setBackgroundResource(R.drawable.bg_dot_online)
            item.btnItemPrimary.text = "Parear"
            item.btnItemPrimary.setOnClickListener { showPinPairingDialog(pc) }
            item.root.setOnClickListener { showPinPairingDialog(pc) }
            binding.discoveredPcsContainer.addView(item.root)
        }
    }

    private fun handleScannedQr(rawQr: String) {
        when (val result = QrPayloadParser.parse(rawQr)) {
            is QrParseResult.Valid -> {
                val payload = result.payload
                val intent = DashboardActivity.createPairCodeIntent(
                    context = this,
                    hosts = payload.hosts,
                    port = payload.port,
                    path = payload.path,
                    serverId = payload.serverId,
                    code = payload.code,
                    pcName = payload.name,
                    deviceName = appPreferences.deviceName
                )
                startActivity(intent)
            }
            is QrParseResult.Expired -> {
                showSimpleAlert(
                    "QR Code expirado",
                    "Este código de pareamento expirou. Clique em 'Gerar novo código' na tela Conectar celular do PC e escaneie novamente."
                )
            }
            is QrParseResult.WrongApp -> {
                showSimpleAlert(
                    "QR Code não reconhecido",
                    "Este QR Code não pertence ao NyFusion Monitor."
                )
            }
            is QrParseResult.UnsupportedVersion -> {
                showSimpleAlert(
                    "Versão do QR não suportada",
                    "Este QR usa a versão ${result.foundVersion}. Atualize o NyFusion Mobile para parear com este PC."
                )
            }
            is QrParseResult.InvalidFormat -> {
                showSimpleAlert("QR Code inválido", result.reason)
            }
        }
    }

    private fun showPinPairingDialog(discovered: DiscoveredPc?) {
        val dialogBinding = DialogPairPinBinding.inflate(layoutInflater)
        if (discovered != null) {
            dialogBinding.tvPairTitle.text = "Parear com ${discovered.name}"
            dialogBinding.etHost.setText(discovered.primaryHost)
            dialogBinding.etPort.setText(discovered.port.toString())
        } else {
            dialogBinding.tvPairTitle.text = "Conectar por IP / PIN"
            dialogBinding.etPort.setText(ProtocolConstants.DEFAULT_PORT.toString())
        }
        dialogBinding.etDeviceName.setText(appPreferences.deviceName)

        val dialog = AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .create()

        dialogBinding.btnCancelPin.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnConfirmPin.setOnClickListener {
            val rawHost = dialogBinding.etHost.text?.toString()?.trim().orEmpty()
            val port = dialogBinding.etPort.text?.toString()?.trim()?.toIntOrNull()
            val normalizedPin = PinSanitizer.normalize(dialogBinding.etPin.text?.toString())
            val deviceName = dialogBinding.etDeviceName.text?.toString()?.trim().orEmpty()
                .ifEmpty { appPreferences.deviceName }

            val errorMsg = when {
                !LanAddressValidator.isAllowedHost(rawHost) ->
                    "Informe um endereço IP ou host válido da rede local (ex.: 192.168.0.30 ou PC.local)."
                port == null || port !in 1..65535 ->
                    "Informe uma porta válida entre 1 e 65535 (padrão: 47800)."
                normalizedPin == null ->
                    "Digite os 6 dígitos do PIN exibido no PC (ex.: 248 913)."
                else -> null
            }

            if (errorMsg != null) {
                dialogBinding.tvPairError.text = errorMsg
                dialogBinding.tvPairError.visibility = View.VISIBLE
                return@setOnClickListener
            }

            appPreferences.deviceName = deviceName
            val hosts = if (discovered != null && rawHost == discovered.primaryHost) {
                discovered.hosts
            } else {
                listOf(rawHost)
            }

            dialog.dismiss()
            val intent = DashboardActivity.createPairPinIntent(
                context = this,
                hosts = hosts,
                port = port!!,
                path = discovered?.path ?: ProtocolConstants.DEFAULT_PATH,
                expectedServerId = discovered?.serverId,
                pin = normalizedPin!!,
                pcName = discovered?.name ?: rawHost,
                deviceName = deviceName
            )
            startActivity(intent)
        }

        dialog.show()
    }

    private fun openDashboardSaved(serverId: String) {
        appPreferences.lastSinglePcServerId = serverId
        startActivity(DashboardActivity.createSavedPcIntent(this, serverId))
    }

    private fun confirmRemoveSavedPc(pc: SavedPc) {
        AlertDialog.Builder(this)
            .setTitle("Esquecer ${pc.pcName}?")
            .setMessage("As credenciais salvas deste PC serão removidas do aparelho. Você precisará parear novamente para conectar.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Esquecer") { _, _ ->
                credentialStore.remove(pc.serverId)
                SessionRegistry.obtainPool(this, "1.0").removeAndRelease(pc.serverId)
                Toast.makeText(this, "${pc.pcName} removido.", Toast.LENGTH_SHORT).show()
                renderLists()
            }
            .show()
    }

    private fun tryLaunchDefaultStartScreen(): Boolean {
        val savedPcs = credentialStore.getAll()
        if (savedPcs.isEmpty()) return false
        return when (appPreferences.startScreenMode) {
            AppPreferences.START_MODE_MULTI -> {
                startActivity(MultiPcDashboardActivity.createIntent(this))
                finish()
                true
            }
            AppPreferences.START_MODE_SINGLE -> {
                val targetId = appPreferences.lastSinglePcServerId
                    ?.takeIf { id -> savedPcs.any { it.serverId == id } }
                    ?: savedPcs.first().serverId
                startActivity(DashboardActivity.createSavedPcIntent(this, targetId))
                finish()
                true
            }
            else -> false
        }
    }

    private fun showStartModeDialog() {
        val modes = arrayOf(
            AppPreferences.START_MODE_LIST,
            AppPreferences.START_MODE_SINGLE,
            AppPreferences.START_MODE_MULTI
        )
        val labels = arrayOf(
            getString(R.string.multi_pc_start_list),
            getString(R.string.multi_pc_start_single),
            getString(R.string.multi_pc_start_multi)
        )
        val currentIdx = modes.indexOf(appPreferences.startScreenMode).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(R.string.multi_pc_settings_default_start)
            .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                appPreferences.startScreenMode = modes[which]
                dialog.dismiss()
            }
            .setNegativeButton(R.string.multi_pc_settings_cancel, null)
            .show()
    }

    private fun showSimpleAlert(title: String, message: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("Entendi", null)
            .show()
    }

    companion object {
        private const val EXTRA_SKIP_AUTO_START = "extra_skip_auto_start"

        fun createListIntent(context: android.content.Context): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_SKIP_AUTO_START, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
