package com.raphael.labelprinter

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var printerStatus: TextView
    private lateinit var pdfStatus: TextView
    private lateinit var activityStatus: TextView
    private lateinit var selectPdfButton: Button
    private lateinit var connectButton: Button
    private lateinit var printButton: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var printModeGroup: RadioGroup
    private lateinit var radioAll: RadioButton
    private lateinit var radioRange: RadioButton
    private lateinit var rangeInputContainer: View
    private lateinit var pageRangeInput: EditText
    private lateinit var qualitySpinner: Spinner
    private lateinit var labelSizeSpinner: Spinner
    private lateinit var calibrationXLabel: TextView
    private lateinit var calibrationYLabel: TextView
    private lateinit var calibrationScaleLabel: TextView
    private lateinit var calibrationXSeek: SeekBar
    private lateinit var calibrationYSeek: SeekBar
    private lateinit var calibrationScaleSeek: SeekBar
    private lateinit var calibrationResetButton: Button
    private lateinit var versionLabel: TextView
    private lateinit var checkUpdateLabel: TextView

    private lateinit var session: RetainedPrinterSession
    private val printerClient: BluetoothPrinterClient
        get() = session.printerClient
    private val ioExecutor
        get() = session.ioExecutor
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var selectedPdf: Uri?
        get() = session.selectedPdf
        set(value) { session.selectedPdf = value }
    private val busy: Boolean
        get() = session.busy
    private var receiverRegistered = false
    private val discoveredDevices: MutableMap<String, BluetoothDevice>
        get() = session.discoveredDevices
    private var pendingPermissionPrintAfter: Boolean?
        get() = session.pendingPermissionPrintAfter
        set(value) { session.pendingPermissionPrintAfter = value }
    private var pendingEnablePrint: Boolean
        get() = session.pendingEnablePrint
        set(value) { session.pendingEnablePrint = value }
    private var pendingPrintAfterConnection: Boolean
        get() = session.pendingPrintAfterConnection
        set(value) { session.pendingPrintAfterConnection = value }
    private var pendingBondAddress: String?
        get() = session.pendingBondAddress
        set(value) { session.pendingBondAddress = value }
    private var printerDiscoveryInProgress: Boolean
        get() = session.printerDiscoveryInProgress
        set(value) { session.printerDiscoveryInProgress = value }

    private val bluetoothReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context, intent: Intent) {
            val device = intent.bluetoothDeviceExtra()
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    if (device != null) discoveredDevices[device.address] = device
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    if (printerDiscoveryInProgress) finishPrinterDiscovery()
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    if (device == null || device.address != pendingBondAddress) return
                    when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)) {
                        BluetoothDevice.BOND_BONDED -> {
                            pendingBondAddress = null
                            connectSpecificDevice(device, pendingPrintAfterConnection)
                        }
                        BluetoothDevice.BOND_NONE -> {
                            val previous = intent.getIntExtra(
                                BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE,
                                BluetoothDevice.ERROR,
                            )
                            if (previous == BluetoothDevice.BOND_BONDING) {
                                pendingBondAddress = null
                                showFailure(R.string.connection_failed)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        session = (lastNonConfigurationInstance as? RetainedPrinterSession)
            ?: RetainedPrinterSession(applicationContext)
        setContentView(R.layout.activity_main)

        printerStatus = findViewById(R.id.printerStatus)
        pdfStatus = findViewById(R.id.pdfStatus)
        activityStatus = findViewById(R.id.activityStatus)
        selectPdfButton = findViewById(R.id.selectPdfButton)
        connectButton = findViewById(R.id.connectButton)
        printButton = findViewById(R.id.printButton)
        progressBar = findViewById(R.id.progressBar)
        printModeGroup = findViewById(R.id.printModeGroup)
        radioAll = findViewById(R.id.radioAll)
        radioRange = findViewById(R.id.radioRange)
        rangeInputContainer = findViewById(R.id.rangeInputContainer)
        pageRangeInput = findViewById(R.id.pageRangeInput)
        qualitySpinner = findViewById(R.id.qualitySpinner)
        labelSizeSpinner = findViewById(R.id.labelSizeSpinner)
        calibrationXLabel = findViewById(R.id.calibrationXLabel)
        calibrationYLabel = findViewById(R.id.calibrationYLabel)
        calibrationScaleLabel = findViewById(R.id.calibrationScaleLabel)
        calibrationXSeek = findViewById(R.id.calibrationXSeek)
        calibrationYSeek = findViewById(R.id.calibrationYSeek)
        calibrationScaleSeek = findViewById(R.id.calibrationScaleSeek)
        calibrationResetButton = findViewById(R.id.calibrationResetButton)
        versionLabel = findViewById(R.id.versionLabel)
        checkUpdateLabel = findViewById(R.id.checkUpdateLabel)

        bluetoothAdapter =
            (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        registerBluetoothReceiver()

        selectPdfButton.setOnClickListener { choosePdf() }
        connectButton.setOnClickListener { requestConnection(printAfter = false) }
        printButton.setOnClickListener {
            if (selectedPdf == null) {
                Toast.makeText(this, R.string.select_pdf_first, Toast.LENGTH_SHORT).show()
                session.printContinuation.waitForPdf()
                choosePdf()
            } else {
                val validation = validatePageRange()
                if (validation == null) return@setOnClickListener
                requestConnection(printAfter = true)
            }
        }

        printModeGroup.setOnCheckedChangeListener { _, checkedId ->
            session.printModeIsAll = checkedId == R.id.radioAll
            updatePrintModeUI()
        }
        pageRangeInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                session.pageRangeText = s?.toString().orEmpty()
                updatePrintModeUI()
            }
        })
        pageRangeInput.setText(session.pageRangeText)
        if (session.printModeIsAll) radioAll.isChecked = true else radioRange.isChecked = true
        updatePrintModeUI()

        val qualityNames = PrintQuality.entries.map { it.displayName }
        qualitySpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, qualityNames).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        qualitySpinner.setSelection(session.printQualityOrdinal.coerceIn(0, qualityNames.lastIndex))
        qualitySpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                session.printQualityOrdinal = position
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        loadCalibration()
        val labelSizeNames = LabelSize.entries.map { it.displayName }
        labelSizeSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labelSizeNames).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        labelSizeSpinner.setSelection(session.labelSizeOrdinal.coerceIn(0, labelSizeNames.lastIndex))
        labelSizeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                session.labelSizeOrdinal = position
                saveCalibration()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        calibrationXSeek.progress = session.calibrationOffsetXDots + 40
        calibrationYSeek.progress = session.calibrationOffsetYDots + 40
        calibrationScaleSeek.progress = session.calibrationScalePercent - 90
        val calibrationListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                session.calibrationOffsetXDots = calibrationXSeek.progress - 40
                session.calibrationOffsetYDots = calibrationYSeek.progress - 40
                session.calibrationScalePercent = calibrationScaleSeek.progress + 90
                updateCalibrationLabels()
                if (fromUser) saveCalibration()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }
        calibrationXSeek.setOnSeekBarChangeListener(calibrationListener)
        calibrationYSeek.setOnSeekBarChangeListener(calibrationListener)
        calibrationScaleSeek.setOnSeekBarChangeListener(calibrationListener)
        calibrationResetButton.setOnClickListener {
            calibrationXSeek.progress = 40
            calibrationYSeek.progress = 40
            calibrationScaleSeek.progress = 10
            saveCalibration()
        }
        updateCalibrationLabels()
        updatePrintModeLabels()

        versionLabel.text = getString(R.string.version_label, AppUpdateChecker.currentVersion(this))
        checkUpdateLabel.setOnClickListener { checkForAppUpdate(manual = true) }

        session.attach(this)
        if (selectedPdf == null) restoreSelectedPdf() else renderPdfStatus()
        consumeIncomingPdf(intent)
        updatePrinterStatus()
        setBusy(busy)
        resumePendingBluetoothOperation()
        if (!busy) maybeAutoConnect()
        checkForAppUpdate(manual = false)
    }

    override fun onRetainNonConfigurationInstance(): Any = session

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeIncomingPdf(intent)
    }

    @Deprecated("Uses the platform picker for broad Android compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQUEST_PICK_PDF -> {
                val uri = data?.data
                if (resultCode == RESULT_OK && uri != null) {
                    rememberPdf(uri, data.flags)
                } else {
                    session.printContinuation.cancel()
                }
            }
            REQUEST_ENABLE_BLUETOOTH -> {
                val printAfter = pendingEnablePrint
                pendingEnablePrint = false
                if (resultCode == RESULT_OK || bluetoothAdapter?.isEnabled == true) {
                    requestConnection(printAfter)
                } else {
                    showFailure(R.string.bluetooth_disabled)
                }
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_BLUETOOTH_PERMISSIONS) return
        val printAfter = pendingPermissionPrintAfter
        pendingPermissionPrintAfter = null
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            if (printAfter != null) requestConnection(printAfter)
        } else {
            showFailure(R.string.permission_denied)
        }
    }

    @SuppressLint("MissingPermission")
    override fun onDestroy() {
        if (receiverRegistered) unregisterReceiver(bluetoothReceiver)
        session.detach(this)
        if (!isChangingConfigurations) {
            printerDiscoveryInProgress = false
            bluetoothAdapter?.cancelDiscovery()
            session.close()
        }
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun choosePdf() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQUEST_PICK_PDF)
    }

    private fun consumeIncomingPdf(intent: Intent?) {
        if (intent == null) return
        val uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> intent.streamUriExtra() ?: intent.clipData?.getItemAt(0)?.uri
            else -> null
        }
        if (uri != null && uri != selectedPdf) rememberPdf(uri, intent.flags)
    }

    private fun rememberPdf(uri: Uri, grantFlags: Int) {
        val previousPdf = selectedPdf
        selectedPdf = uri
        inspectPdf(uri, grantFlags, previousPdf, restoring = false)
        setBusy(busy)
    }

    private fun restoreSelectedPdf() {
        val stored = storedPdfUri() ?: return
        val uri = Uri.parse(stored)
        if (!hasPersistedReadGrant(uri)) {
            storePdfUri(null)
            return
        }
        selectedPdf = uri
        inspectPdf(uri, grantFlags = null, previousPdf = null, restoring = true)
    }

    private fun inspectPdf(
        uri: Uri,
        grantFlags: Int?,
        previousPdf: Uri?,
        restoring: Boolean,
    ) {
        activityStatus.setText(R.string.status_reading_pdf)
        ioExecutor.execute {
            runCatching {
                resolveDisplayName(uri) to PdfLabelRenderer.pageCount(this, uri)
            }.onSuccess { (name, pages) ->
                session.postUi { activity ->
                    activity.completePdfInspection(
                        uri = uri,
                        name = name,
                        pages = pages,
                        grantFlags = grantFlags,
                        restoring = restoring,
                    )
                }
            }.onFailure {
                session.postUi { activity ->
                    activity.failPdfInspection(uri, previousPdf, restoring)
                }
            }
        }
    }

    private fun completePdfInspection(
        uri: Uri,
        name: String,
        pages: Int,
        grantFlags: Int?,
        restoring: Boolean,
    ) {
        if (selectedPdf != uri) return
        if (!restoring) {
            val persisted = hasPersistedReadGrant(uri) ||
                (grantFlags != null && takePersistedReadGrant(uri, grantFlags))
            applyPdfGrantUpdate(
                PdfGrantPolicy.acceptSelection(
                    previousPersistedUri = storedPdfUri(),
                    newUri = uri.toString(),
                    newUriIsPersisted = persisted,
                ),
            )
        }
        session.pdfDisplayName = name
        session.pdfPageCount = pages
        renderPdfStatus()
        activityStatus.setText(R.string.status_ready)
        setBusy(busy)
        if (!restoring && session.printContinuation.consumeAfterPdfAccepted()) {
            requestConnection(printAfter = true)
        }
    }

    private fun failPdfInspection(uri: Uri, previousPdf: Uri?, restoring: Boolean) {
        if (selectedPdf != uri) return
        if (restoring) {
            releasePersistedReadGrant(uri)
            storePdfUri(null)
            selectedPdf = null
            session.pdfDisplayName = null
            session.pdfPageCount = null
        } else {
            selectedPdf = previousPdf
            if (previousPdf == null) {
                session.pdfDisplayName = null
                session.pdfPageCount = null
            }
            session.printContinuation.cancel()
        }
        renderPdfStatus()
        showFailure(R.string.pdf_read_failed)
    }

    private fun takePersistedReadGrant(uri: Uri, grantFlags: Int): Boolean {
        if (!PdfGrantPolicy.canPersistReadGrant(grantFlags)) return false
        return runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
            true
        }.getOrDefault(false)
    }

    private fun hasPersistedReadGrant(uri: Uri): Boolean = runCatching {
        contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission
        }
    }.getOrDefault(false)

    private fun applyPdfGrantUpdate(update: PdfGrantUpdate) {
        update.releaseUris.forEach { releasePersistedReadGrant(Uri.parse(it)) }
        storePdfUri(update.persistedUri)
    }

    private fun releasePersistedReadGrant(uri: Uri) {
        runCatching {
            contentResolver.releasePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }

    private fun storedPdfUri(): String? =
        getSharedPreferences(DOCUMENT_PREFERENCES, MODE_PRIVATE)
            .getString(KEY_PDF_URI, null)

    private fun storePdfUri(uri: String?) {
        getSharedPreferences(DOCUMENT_PREFERENCES, MODE_PRIVATE)
            .edit()
            .apply {
                if (uri == null) remove(KEY_PDF_URI) else putString(KEY_PDF_URI, uri)
            }
            .apply()
    }

    private fun loadCalibration() {
        val prefs = getSharedPreferences(DOCUMENT_PREFERENCES, MODE_PRIVATE)
        session.labelSizeOrdinal = prefs.getInt(KEY_LABEL_SIZE, LabelSize.SIZE_78X100.ordinal)
        session.calibrationOffsetXDots = prefs.getInt(KEY_CALIBRATION_X, 0).coerceIn(-40, 40)
        session.calibrationOffsetYDots = prefs.getInt(KEY_CALIBRATION_Y, 0).coerceIn(-40, 40)
        session.calibrationScalePercent = prefs.getInt(KEY_CALIBRATION_SCALE, 100).coerceIn(90, 110)
    }

    private fun saveCalibration() {
        getSharedPreferences(DOCUMENT_PREFERENCES, MODE_PRIVATE).edit()
            .putInt(KEY_LABEL_SIZE, session.labelSizeOrdinal)
            .putInt(KEY_CALIBRATION_X, session.calibrationOffsetXDots)
            .putInt(KEY_CALIBRATION_Y, session.calibrationOffsetYDots)
            .putInt(KEY_CALIBRATION_SCALE, session.calibrationScalePercent)
            .apply()
    }

    private fun updateCalibrationLabels() {
        fun mm(dots: Int): String = String.format(java.util.Locale.US, "%+.1f", dots / 8.0)
        calibrationXLabel.text = getString(R.string.calibration_x, mm(session.calibrationOffsetXDots))
        calibrationYLabel.text = getString(R.string.calibration_y, mm(session.calibrationOffsetYDots))
        calibrationScaleLabel.text = getString(R.string.calibration_scale, session.calibrationScalePercent)
    }

    private fun renderPdfStatus() {
        val name = session.pdfDisplayName
        val pages = session.pdfPageCount
        if (selectedPdf != null && name != null && pages != null) {
            pdfStatus.text = getString(R.string.pdf_pages, name, pages)
        } else {
            pdfStatus.setText(R.string.no_pdf)
        }
        updatePrintModeLabels()
        updatePrintModeUI()
    }

    private fun updatePrintModeLabels() {
        val total = session.pdfPageCount
        if (total != null && total > 0) {
            radioAll.text = getString(R.string.print_mode_all, total)
            radioAll.isEnabled = true
            radioRange.isEnabled = true
            pageRangeInput.isEnabled = true
        } else {
            radioAll.text = getString(R.string.print_mode_all, 0)
            // keep enabled so user sees options even before pdf, but hint
        }
    }

    private fun updatePrintModeUI() {
        val isAll = session.printModeIsAll
        rangeInputContainer.visibility = if (isAll) View.GONE else View.VISIBLE
        // update print button text to reflect mode
        val total = session.pdfPageCount
        printButton.text = if (isAll) {
            getString(R.string.print_all)
        } else {
            val raw = session.pageRangeText.trim()
            if (raw.isEmpty()) getString(R.string.print_all) else getString(R.string.print_all) + " ($raw)"
        }
        // keep button enabled unless busy
        if (!busy) printButton.isEnabled = true
    }

    private fun validatePageRange(): List<Int>? {
        val total = session.pdfPageCount
        if (selectedPdf == null || total == null) return emptyList()
        if (session.printModeIsAll) return (1..total).toList()
        val input = session.pageRangeText
        if (input.isBlank()) {
            showFailure(R.string.page_range_empty)
            Toast.makeText(this, R.string.page_range_empty, Toast.LENGTH_LONG).show()
            return null
        }
        return try {
            PageRangeParser.parse(input, total)
        } catch (e: IllegalArgumentException) {
            activityStatus.text = getString(R.string.status_error, e.message ?: getString(R.string.page_range_invalid))
            Toast.makeText(this, e.message ?: getString(R.string.page_range_invalid), Toast.LENGTH_LONG).show()
            null
        }
    }

    private fun resolveSelectedPages(): List<Int>? {
        val total = session.pdfPageCount ?: return null
        return if (session.printModeIsAll) null
        else try {
            PageRangeParser.parse(session.pageRangeText, total)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun checkForAppUpdate(manual: Boolean) {
        val current = AppUpdateChecker.currentVersion(this)
        if (manual) {
            checkUpdateLabel.isEnabled = false
            checkUpdateLabel.setText(R.string.update_checking)
        }
        AppUpdateChecker.checkAsync(
            currentVersion = current,
            onResult = { manifest ->
                session.postUi { activity ->
                    activity.checkUpdateLabel.isEnabled = true
                    activity.checkUpdateLabel.setText(R.string.update_check)
                    if (manifest != null) {
                        activity.showUpdateDialog(manifest, current)
                    } else if (manual) {
                        Toast.makeText(activity, activity.getString(R.string.update_none, current), Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onError = { err ->
                session.postUi { activity ->
                    activity.checkUpdateLabel.isEnabled = true
                    activity.checkUpdateLabel.setText(R.string.update_check)
                    if (manual) {
                        Toast.makeText(activity, "${activity.getString(R.string.update_error)}: ${err.message}", Toast.LENGTH_LONG).show()
                    }
                }
            },
        )
    }

    private fun showUpdateDialog(manifest: UpdateManifest, currentVersion: String) {
        val msg = getString(
            R.string.update_available_msg,
            manifest.version,
            currentVersion,
            manifest.notes ?: "-",
        )
        AlertDialog.Builder(this)
            .setTitle(manifest.title ?: getString(R.string.update_available_title))
            .setMessage(msg)
            .setPositiveButton(R.string.update_btn_now) { _, _ ->
                AppUpdateChecker.openUpdateUrl(this, manifest.apkUrl)
            }
            .setNegativeButton(R.string.update_btn_later, null)
            .setCancelable(!manifest.mandatory)
            .show()
    }

    private fun resolveDisplayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) {
                val index = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) return it.getString(index)
            }
        }
        return uri.lastPathSegment ?: "label.pdf"
    }

    private fun requestConnection(printAfter: Boolean) {
        if (!hasBluetoothPermissions()) {
            pendingPermissionPrintAfter = printAfter
            requestPermissions(requiredBluetoothPermissions(), REQUEST_BLUETOOTH_PERMISSIONS)
            return
        }
        val adapter = bluetoothAdapter
        if (adapter == null) {
            showFailure(R.string.bluetooth_not_supported)
            return
        }
        @SuppressLint("MissingPermission")
        if (!adapter.isEnabled) {
            pendingEnablePrint = printAfter
            @Suppress("DEPRECATION")
            startActivityForResult(
                Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE),
                REQUEST_ENABLE_BLUETOOTH,
            )
            return
        }
        connectBestDevice(printAfter)
    }

    @SuppressLint("MissingPermission")
    private fun connectBestDevice(printAfter: Boolean) {
        if (busy) {
            Toast.makeText(this, R.string.busy, Toast.LENGTH_SHORT).show()
            return
        }
        setBusy(true)
        val displayName = printerClient.savedName ?: "XP-420B"
        activityStatus.text = getString(R.string.status_connecting, displayName)
        ioExecutor.execute {
            val attemptedAddress = runCatching {
                printerClient.bestPairedDevice()?.address
            }.getOrNull()
            try {
                val connected = printerClient.connectBest()
                session.failedAutomaticAddress = null
                session.postUi { activity ->
                    activity.showConnected(connected)
                    if (!printAfter) {
                        activity.setBusy(false)
                        activity.activityStatus.text =
                            activity.getString(R.string.status_connected, connected.name)
                    }
                }
                if (printAfter) printSelectedPdf()
            } catch (_: Exception) {
                printerClient.close()
                session.failedAutomaticAddress = attemptedAddress
                session.postUi { activity ->
                    activity.setBusy(false)
                    activity.startPrinterDiscovery(printAfter)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startPrinterDiscovery(printAfter: Boolean) {
        val adapter = bluetoothAdapter ?: run {
            showFailure(R.string.bluetooth_not_supported)
            return
        }
        pendingPrintAfterConnection = printAfter
        discoveredDevices.clear()
        adapter.bondedDevices.orEmpty().forEach { discoveredDevices[it.address] = it }
        printerDiscoveryInProgress = false
        if (adapter.isDiscovering) adapter.cancelDiscovery()
        setBusy(true)
        activityStatus.setText(R.string.status_scanning)
        printerDiscoveryInProgress = adapter.startDiscovery()
        if (!printerDiscoveryInProgress) {
            setBusy(false)
            showFailure(R.string.no_printer_found)
        }
    }

    @SuppressLint("MissingPermission")
    private fun finishPrinterDiscovery() {
        if (!printerDiscoveryInProgress) return
        printerDiscoveryInProgress = false
        setBusy(false)
        val devices = discoveredDevices.values.toList()
        val candidates = devices.map { PrinterCandidate(it.name, it.address) }
        val preferred = PrinterCandidateSelector.select(
            candidates = candidates,
            savedAddress = printerClient.savedAddress,
            excludedAddress = session.failedAutomaticAddress,
        )
        if (preferred != null) {
            val device = devices.first { it.address == preferred.address }
            prepareDevice(device, pendingPrintAfterConnection)
            return
        }
        if (devices.isEmpty()) {
            showFailure(R.string.no_printer_found)
            return
        }

        val labels = devices.map { device ->
            val name = device.name?.takeIf { it.isNotBlank() } ?: device.address
            "$name\n${device.address}"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.choose_printer)
            .setItems(labels) { _, which -> prepareDevice(devices[which], pendingPrintAfterConnection) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun prepareDevice(device: BluetoothDevice, printAfter: Boolean) {
        session.failedAutomaticAddress = null
        pendingPrintAfterConnection = printAfter
        if (device.bondState == BluetoothDevice.BOND_BONDED) {
            connectSpecificDevice(device, printAfter)
            return
        }

        pendingBondAddress = device.address
        setBusy(true)
        activityStatus.text = getString(R.string.status_pairing, device.name ?: "XP-420B")
        if (!device.createBond()) {
            pendingBondAddress = null
            showFailure(R.string.connection_failed)
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectSpecificDevice(device: BluetoothDevice, printAfter: Boolean) {
        setBusy(true)
        activityStatus.text = getString(R.string.status_connecting, device.name ?: "XP-420B")
        ioExecutor.execute {
            try {
                val connected = printerClient.connect(device)
                session.postUi { activity ->
                    activity.showConnected(connected)
                    if (!printAfter) {
                        activity.setBusy(false)
                        activity.activityStatus.text =
                            activity.getString(R.string.status_connected, connected.name)
                    }
                }
                if (printAfter) printSelectedPdf()
            } catch (_: Exception) {
                session.postUi { activity ->
                    activity.showFailure(R.string.connection_failed)
                }
            }
        }
    }

    private fun printSelectedPdf() {
        val uri = selectedPdf
        if (uri == null) {
            session.postUi { activity ->
                activity.showFailure(R.string.select_pdf_first)
            }
            return
        }
        val selectedPages = resolveSelectedPages()
        // validate again on bg thread (catch invalid range after rotation etc.)
        if (!session.printModeIsAll && selectedPages == null) {
            session.postUi { activity ->
                activity.showFailure(R.string.page_range_invalid)
            }
            return
        }
        val quality = PrintQuality.fromOrdinal(session.printQualityOrdinal)
        try {
            val total = PdfLabelRenderer.printAll(
                context = applicationContext,
                uri = uri,
                output = printerClient.outputStream(),
                selectedPages = selectedPages,
                quality = quality,
                labelSize = LabelSize.fromOrdinal(session.labelSizeOrdinal),
                offsetXDots = session.calibrationOffsetXDots,
                offsetYDots = session.calibrationOffsetYDots,
                scalePercent = session.calibrationScalePercent,
            ) { page, pageTotal ->
                session.postUi { activity ->
                    activity.activityStatus.text =
                        activity.getString(R.string.status_printing, page, pageTotal)
                }
            }
            session.postUi { activity ->
                activity.setBusy(false)
                activity.activityStatus.text =
                    activity.getString(R.string.status_print_complete, total)
                Toast.makeText(
                    activity,
                    activity.getString(R.string.status_print_complete, total),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        } catch (_: Exception) {
            printerClient.close()
            session.postUi { activity ->
                activity.updatePrinterStatus()
                activity.showFailure(R.string.print_failed)
            }
        }
    }

    private fun showConnected(connected: ConnectedPrinter) {
        printerStatus.text = getString(R.string.printer_connected, connected.name)
        printerStatus.setTextColor(getColor(R.color.status_ready))
    }

    private fun updatePrinterStatus() {
        if (printerClient.isConnected()) {
            printerStatus.text = getString(
                R.string.printer_connected,
                printerClient.savedName ?: "XP-420B",
            )
            printerStatus.setTextColor(getColor(R.color.status_ready))
        } else {
            printerStatus.setText(R.string.printer_not_connected)
            printerStatus.setTextColor(getColor(R.color.status_idle))
        }
    }

    private fun showFailure(messageResource: Int) {
        setBusy(false)
        val message = getString(messageResource)
        activityStatus.text = getString(R.string.status_error, message)
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun setBusy(value: Boolean) {
        session.busy = value
        progressBar.visibility = if (value) View.VISIBLE else View.GONE
        progressBar.contentDescription = if (value) getString(R.string.accessibility_busy) else null
        selectPdfButton.isEnabled = !value
        connectButton.isEnabled = !value
        printButton.isEnabled = !value
        printModeGroup.isEnabled = !value
        radioAll.isEnabled = !value
        radioRange.isEnabled = !value
        pageRangeInput.isEnabled = !value
        qualitySpinner.isEnabled = !value
        labelSizeSpinner.isEnabled = !value
        calibrationXSeek.isEnabled = !value
        calibrationYSeek.isEnabled = !value
        calibrationScaleSeek.isEnabled = !value
        calibrationResetButton.isEnabled = !value
        if (!value) updatePrintModeUI()
    }

    private fun maybeAutoConnect() {
        if (printerClient.savedAddress == null || !hasBluetoothPermissions()) return
        val adapter = bluetoothAdapter ?: return
        @SuppressLint("MissingPermission")
        if (adapter.isEnabled) connectBestDevice(printAfter = false)
    }

    @SuppressLint("MissingPermission")
    private fun resumePendingBluetoothOperation() {
        if (!hasBluetoothPermissions()) return
        val adapter = bluetoothAdapter ?: return
        val bondAddress = pendingBondAddress
        if (bondAddress != null) {
            val device = runCatching { adapter.getRemoteDevice(bondAddress) }.getOrNull()
            when (device?.bondState) {
                BluetoothDevice.BOND_BONDED -> {
                    pendingBondAddress = null
                    connectSpecificDevice(device, pendingPrintAfterConnection)
                }
                BluetoothDevice.BOND_NONE -> {
                    pendingBondAddress = null
                    setBusy(false)
                    startPrinterDiscovery(pendingPrintAfterConnection)
                }
            }
            return
        }
        if (printerDiscoveryInProgress && !adapter.isDiscovering) {
            finishPrinterDiscovery()
        }
    }

    private fun hasBluetoothPermissions(): Boolean =
        requiredBluetoothPermissions().all {
            checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }

    private fun requiredBluetoothPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun registerBluetoothReceiver() {
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(bluetoothReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(bluetoothReceiver, filter)
        }
        receiverRegistered = true
    }

    @Suppress("DEPRECATION")
    private fun Intent.bluetoothDeviceExtra(): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

    @Suppress("DEPRECATION")
    private fun Intent.streamUriExtra(): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            getParcelableExtra(Intent.EXTRA_STREAM)
        }

    companion object {
        private const val REQUEST_PICK_PDF = 100
        private const val REQUEST_BLUETOOTH_PERMISSIONS = 101
        private const val REQUEST_ENABLE_BLUETOOTH = 102
        private const val DOCUMENT_PREFERENCES = "document_preferences"
        private const val KEY_PDF_URI = "selected_pdf_uri"
        private const val KEY_LABEL_SIZE = "label_size_ordinal"
        private const val KEY_CALIBRATION_X = "calibration_offset_x_dots"
        private const val KEY_CALIBRATION_Y = "calibration_offset_y_dots"
        private const val KEY_CALIBRATION_SCALE = "calibration_scale_percent"
    }
}
