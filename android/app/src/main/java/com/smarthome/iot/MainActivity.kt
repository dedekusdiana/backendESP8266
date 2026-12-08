package com.smarthome.iot

import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import android.Manifest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.smarthome.iot.databinding.ActivityMainBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var labelPrefs: LabelPrefs
    private lateinit var deviceStore: DeviceStore
    private val mainScope = CoroutineScope(Dispatchers.Main)
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var relayAdapter: RelayAdapter
    private lateinit var autoAdapter: AutoAdapter
    private lateinit var sensorAdapter: SensorAdapter

    private var deviceNames: List<String> = emptyList()
    private var selectedDevice: String? = null
    private var isUpdating = false

    private val pollIntervalMs = 15_000L
    private val pollRunnable = object : Runnable {
        override fun run() {
            loadStatus(showSpinner = false)
            handler.postDelayed(this, pollIntervalMs)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        labelPrefs = LabelPrefs(this)
        deviceStore = DeviceStore(this)

        // Push notifikasi: buat channel, subscribe semua device yang tersimpan, minta izin (Android 13+)
        Push.setup(this, deviceStore.list())
        if (Push.needsPermission(this)) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)

        relayAdapter = RelayAdapter(
            labelPrefs = labelPrefs,
            onToggle = { jsonKey, newStatus -> updateField(jsonKey, newStatus) },
            onEditLabel = { jsonKey, currentLabel -> showRenameDialog(currentLabel) { newLabel ->
                selectedDevice?.let { labelPrefs.setLabel(it, jsonKey, newLabel) }
                relayAdapter.refreshLabels()
                autoAdapter.refreshLabels()
            } }
        )
        autoAdapter = AutoAdapter(
            labelPrefs = labelPrefs,
            onChange = { jsonKey, newRaw -> updateField(jsonKey, newRaw) }
        )
        binding.autoRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.autoRecyclerView.adapter = autoAdapter

        sensorAdapter = SensorAdapter()
        binding.sensorRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.sensorRecyclerView.adapter = sensorAdapter

        binding.relayRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.relayRecyclerView.adapter = relayAdapter

        setupSuhuCard(binding.cardSuhu1.tvSuhuTitle, binding.cardSuhu1.btnEditSuhuTitle, SUHU_FIELDS[0].jsonKey)
        setupSuhuCard(binding.cardSuhu2.tvSuhuTitle, binding.cardSuhu2.btnEditSuhuTitle, SUHU_FIELDS[1].jsonKey)
        setupSuhuCard(binding.cardSuhu3.tvSuhuTitle, binding.cardSuhu3.btnEditSuhuTitle, SUHU_FIELDS[2].jsonKey)

        binding.swipeRefresh.setOnRefreshListener {
            loadDeviceListThenStatus()
        }

        binding.deviceSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                val device = deviceNames.getOrNull(position) ?: return
                binding.tvSelectedDeviceName.text = device
                if (device != selectedDevice) {
                    selectedDevice = device
                    refreshSuhuTitles()
                    loadStatus(showSpinner = true)
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        binding.btnAddDevice.setOnClickListener { showAddDeviceDialog() }
        binding.btnRemoveDevice.setOnClickListener { confirmRemoveDevice() }

        loadDeviceListThenStatus()
        // Pertama kali install (belum ada device) -> langsung minta pelanggan menambahkan device
        if (deviceStore.list().isEmpty()) showAddDeviceDialog()
    }

    override fun onResume() {
        super.onResume()
        handler.postDelayed(pollRunnable, pollIntervalMs)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(pollRunnable)
    }

    private fun setupSuhuCard(
        titleView: android.widget.TextView,
        editButton: android.widget.ImageButton,
        jsonKey: String
    ) {
        editButton.setOnClickListener {
            showRenameDialog(titleView.text.toString()) { newLabel ->
                selectedDevice?.let { labelPrefs.setLabel(it, jsonKey, newLabel) }
                titleView.text = newLabel
            }
        }
    }

    private fun refreshSuhuTitles() {
        val device = selectedDevice ?: return
        binding.cardSuhu1.tvSuhuTitle.text = labelPrefs.getLabel(device, SUHU_FIELDS[0].jsonKey, SUHU_FIELDS[0].label)
        binding.cardSuhu2.tvSuhuTitle.text = labelPrefs.getLabel(device, SUHU_FIELDS[1].jsonKey, SUHU_FIELDS[1].label)
        binding.cardSuhu3.tvSuhuTitle.text = labelPrefs.getLabel(device, SUHU_FIELDS[2].jsonKey, SUHU_FIELDS[2].label)
    }

    private fun showRenameDialog(currentLabel: String, onSave: (String) -> Unit) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(currentLabel)
            setSelection(currentLabel.length)
        }

        AlertDialog.Builder(this)
            .setTitle("Ubah nama")
            .setView(input)
            .setPositiveButton("Simpan") { _, _ ->
                val newLabel = input.text.toString().trim()
                if (newLabel.isNotEmpty()) onSave(newLabel)
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun setDatabaseStatus(connected: Boolean, detail: String? = null) {
        val color = if (connected) "#2E7D32" else "#D32F2F"
        val bg = if (connected) "#E8F5E9" else "#FFEBEE"
        binding.tvDatabaseStatus.text = "\u25CF " + if (connected) "Connected" else "Terputus"
        binding.tvDatabaseStatus.setTextColor(Color.parseColor(color))
        binding.tvDatabaseStatus.backgroundTintList =
            android.content.res.ColorStateList.valueOf(Color.parseColor(bg))
        if (detail != null) binding.tvConnectionInfo.text = detail
    }

    private fun setDeviceStatusVisual(online: Boolean) {
        val color = if (online) "#2E7D32" else "#D32F2F"
        val bg = if (online) "#E8F5E9" else "#FFEBEE"
        binding.tvDeviceStatus.text = "\u25CF " + if (online) "Online" else "Offline"
        binding.tvDeviceStatus.setTextColor(Color.parseColor(color))
        binding.tvDeviceStatus.backgroundTintList =
            android.content.res.ColorStateList.valueOf(Color.parseColor(bg))
    }

    /** Pisahkan teks gabungan "26.2C, 70%RH" -> Pair("26.2°C", "70%RH"). */
    private fun parseSuhuText(raw: String): Pair<String, String> {
        val parts = raw.split(",").map { it.trim() }
        val tempPart = parts.getOrNull(0) ?: "--"
        val humidPart = parts.getOrNull(1) ?: "--"
        val tempFormatted = if (tempPart.endsWith("C", ignoreCase = true) && !tempPart.contains("\u00B0")) {
            tempPart.dropLast(1) + "\u00B0C"
        } else tempPart
        return tempFormatted to humidPart
    }

    /** Daftar device diambil dari HP (device yang sudah ditambahkan pelanggan), bukan dari server. */
    private fun loadDeviceListThenStatus() {
        deviceNames = deviceStore.list()

        if (deviceNames.isEmpty()) {
            selectedDevice = null
            binding.deviceSpinner.adapter = null
            binding.tvSelectedDeviceName.text = "Belum ada device"
            binding.relayRecyclerView.alpha = 0.4f
            binding.autoRecyclerView.alpha = 0.4f
            binding.progressBar.visibility = android.view.View.GONE
            binding.swipeRefresh.isRefreshing = false
            return
        }

        binding.relayRecyclerView.alpha = 1.0f
        binding.autoRecyclerView.alpha = 1.0f

        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            deviceNames
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.deviceSpinner.adapter = adapter

        val keepIndex = deviceNames.indexOf(selectedDevice).let { if (it >= 0) it else 0 }
        selectedDevice = deviceNames[keepIndex]
        binding.tvSelectedDeviceName.text = selectedDevice
        binding.deviceSpinner.setSelection(keepIndex)
        refreshSuhuTitles()

        loadStatus(showSpinner = true)
    }

    private fun showAddDeviceDialog() {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val flags = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        val inputId = EditText(this).apply {
            hint = "ID device (mis. ESP-A1B2C3)"
            inputType = flags
        }
        val inputCode = EditText(this).apply {
            hint = "Kode aktivasi (mis. ABCDE-FGHJK)"
            inputType = flags
        }
        container.addView(inputId)
        container.addView(inputCode)

        AlertDialog.Builder(this)
            .setTitle("Tambah device")
            .setMessage("ID dan kode aktivasi ada di stiker pada produk.")
            .setView(container)
            .setPositiveButton("Tambah") { _, _ ->
                claimDevice(
                    inputId.text.toString().trim().uppercase(),
                    inputCode.text.toString().trim().uppercase()
                )
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun claimDevice(device: String, code: String) {
        if (device.isEmpty() || code.isEmpty()) {
            Toast.makeText(this, "ID device dan kode aktivasi wajib diisi", Toast.LENGTH_SHORT).show()
            return
        }
        binding.progressBar.visibility = android.view.View.VISIBLE

        mainScope.launch {
            try {
                val response = RetrofitClient.apiService.claim(mapOf("device" to device, "code" to code))
                when {
                    response.isSuccessful -> {
                        deviceStore.add(device, code)
                        selectedDevice = device
                        setDatabaseStatus(true, "Terhubung ke server")
                        Toast.makeText(this@MainActivity, "Device ditambahkan", Toast.LENGTH_SHORT).show()
                        loadDeviceListThenStatus()
                    }
                    response.code() == 403 ->
                        Toast.makeText(this@MainActivity, "ID device atau kode aktivasi salah", Toast.LENGTH_LONG).show()
                    else ->
                        Toast.makeText(this@MainActivity, "Gagal menambahkan (${response.code()})", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                setDatabaseStatus(false, "Tidak terhubung ke server")
                Toast.makeText(this@MainActivity, "Gagal konek: ${e.message}", Toast.LENGTH_SHORT).show()
            } finally {
                binding.progressBar.visibility = android.view.View.GONE
            }
        }
    }

    private fun confirmRemoveDevice() {
        val device = selectedDevice ?: return
        AlertDialog.Builder(this)
            .setTitle("Hapus device dari app?")
            .setMessage("$device dihapus dari app ini saja. Alatnya tetap jalan, dan bisa ditambahkan lagi dengan kode aktivasi di stiker.")
            .setPositiveButton("Hapus") { _, _ ->
                deviceStore.remove(device)
                selectedDevice = null
                loadDeviceListThenStatus()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun loadStatus(showSpinner: Boolean) {
        val device = selectedDevice ?: return
        val code = deviceStore.codeOf(device) ?: return
        if (isUpdating) return
        if (showSpinner) binding.progressBar.visibility = android.view.View.VISIBLE

        mainScope.launch {
            try {
                val response = RetrofitClient.apiService.getStatus(device, code)
                when {
                    response.isSuccessful -> {
                        setDatabaseStatus(true, "Terhubung ke server")
                        response.body()?.let { bindStatus(it) }
                    }
                    response.code() == 404 -> {
                        // Kode benar, tapi alat belum pernah online (belum ada heartbeat masuk)
                        setDatabaseStatus(true, "Terhubung ke server")
                        setDeviceStatusVisual(false)
                    }
                    response.code() == 403 -> {
                        if (showSpinner) {
                            Toast.makeText(
                                this@MainActivity,
                                "Kode aktivasi tidak valid. Hapus device ini lalu tambahkan ulang.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            } catch (e: Exception) {
                setDatabaseStatus(false, "Tidak terhubung ke server")
            } finally {
                binding.progressBar.visibility = android.view.View.GONE
                binding.swipeRefresh.isRefreshing = false
            }
        }
    }

    private fun updateField(jsonKey: String, newValue: String) {
        val device = selectedDevice ?: return
        val code = deviceStore.codeOf(device) ?: return
        isUpdating = true
        binding.progressBar.visibility = android.view.View.VISIBLE

        mainScope.launch {
            try {
                val body = mapOf("device" to device, jsonKey to newValue)
                val response = RetrofitClient.apiService.updateStatus(code, body)
                if (response.isSuccessful) {
                    response.body()?.data?.let { bindStatus(it) }
                } else {
                    Toast.makeText(this@MainActivity, "Gagal update (${response.code()})", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "Gagal konek: ${e.message}", Toast.LENGTH_SHORT).show()
            } finally {
                isUpdating = false
                binding.progressBar.visibility = android.view.View.GONE
            }
        }
    }

    /**
     * Mode "lite" (ESP8266): sembunyikan Suhu, Cuaca, PIR, Pintu/Jendela, dan tile ringkasannya.
     * Relay 3-5 sudah difilter di RelayAdapter lewat visibleRelays(). Auto tetap tampil di kedua chip.
     */
    private fun applyChipLayout(lite: Boolean) {
        val vis = if (lite) android.view.View.GONE else android.view.View.VISIBLE
        binding.headerSensor.visibility = vis
        binding.rowSuhu.visibility = vis
        binding.cardCuaca.visibility = vis
        binding.sensorRecyclerView.visibility = vis
        (binding.tvDashTemp.parent as? android.view.View)?.visibility = vis
        (binding.tvDashDoor.parent as? android.view.View)?.visibility = vis
        (binding.tvDashPir.parent as? android.view.View)?.visibility = vis
    }

    private fun bindStatus(item: DeviceStatusItem) {
        val device = selectedDevice ?: item.device

        binding.tvLastUpdate.text = "Update terakhir: ${TimeUtils.toJakartaTime(item.time)}"

        val (t1, h1) = parseSuhuText(item.valueForSuhu("suhu"))
        val (t2, h2) = parseSuhuText(item.valueForSuhu("suhu2"))
        val (t3, h3) = parseSuhuText(item.valueForSuhu("suhu3"))
        binding.cardSuhu1.tvSuhuValue.text = t1
        binding.cardSuhu1.tvKelembabanValue.text = h1
        binding.cardSuhu2.tvSuhuValue.text = t2
        binding.cardSuhu2.tvKelembabanValue.text = h2
        binding.cardSuhu3.tvSuhuValue.text = t3
        binding.cardSuhu3.tvKelembabanValue.text = h3

        val cuaca = item.cuaca ?: "-"
        binding.tvCuacaValue.text = cuaca
        binding.tvCuacaIcon.text = when (cuaca.lowercase()) {
            "hujan" -> "\uD83C\uDF27\uFE0F"   // 🌧️
            "mendung" -> "\u2601\uFE0F"        // ☁️
            "cerah" -> "\u2600\uFE0F"          // ☀️
            else -> "\u2753"                    // ❓
        }

        val isOnline = item.statusDevice.equals("online", ignoreCase = true)
        setDeviceStatusVisual(isOnline)

        // ESP8266 hanya punya Relay 1-2 + Auto; ESP32 (atau chip belum diketahui) menampilkan semuanya.
        applyChipLayout(item.isLite)

        // Ringkasan rumah hanya memvisualisasikan data yang sudah diterima aplikasi.
        val lightKeys = item.visibleRelays().map { it.jsonKey }.filter { it != "status5" }
        val lightsOn = lightKeys.count { item.valueFor(it).equals("ON", ignoreCase = true) }
        binding.tvDashLights.text = "$lightsOn / ${lightKeys.size} ON"

        binding.tvDashTemp.text = t1
        val doorOpen = item.valueForSensor("status_dor_win").equals("ON", ignoreCase = true)
        val motion = item.valueForSensor("status_pir").equals("ON", ignoreCase = true)
        binding.tvDashDoor.text = if (doorOpen) "Buka" else "Tutup"
        binding.tvDashDoor.setTextColor(Color.parseColor(if (doorOpen) "#C62828" else "#2E7D32"))
        binding.tvDashPir.text = if (motion) "Ada gerak" else "Aman"
        binding.tvDashPir.setTextColor(Color.parseColor(if (motion) "#C62828" else "#2E7D32"))

        relayAdapter.submitStatus(device, item, isOnline)
        autoAdapter.submitStatus(device, item, isOnline)
        sensorAdapter.submitStatus(item)
    }
}
