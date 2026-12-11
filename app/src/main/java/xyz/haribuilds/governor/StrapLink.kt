package xyz.haribuilds.governor

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelUuid
import xyz.haribuilds.governor.gfdi.Cobs
import xyz.haribuilds.governor.gfdi.Gfdi
import xyz.haribuilds.governor.gfdi.Hrm600Session
import xyz.haribuilds.governor.physio.DfaTracker
import xyz.haribuilds.governor.physio.RrDedup
import xyz.haribuilds.governor.gfdi.Hrm600
import android.os.SystemClock
import java.util.ArrayDeque
import java.util.Locale

/**
 * Link to the Garmin HRM 600:
 *  1. find the strap (bonded device, MAC from adb, or a scan for the HR service) and bond if needed,
 *  2. subscribe to standard heart rate (0x2A37) as a liveness check,
 *  3. open Multi-Link, register REALTIME_HR and GFDI (OpenRD order),
 *  4. run the GFDI handshake ([Hrm600Session]) and log type 21 running dynamics,
 *  5. log every raw notification as hex, so a failed handshake can be debugged offline.
 *
 * All GATT calls are serialised on one HandlerThread through [ops]; Android
 * drops a GATT request issued while another is still in flight.
 */
@SuppressLint("MissingPermission") // The service only starts after the activity/adb has granted the BT permissions.
class StrapLink(private val context: Context, private val log: RunLog, private val macOverride: String?) {
    private val adapter: BluetoothAdapter =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    private val thread = HandlerThread("strap").apply { start() }
    private val handler = Handler(thread.looper)

    private var gatt: BluetoothGatt? = null
    private var scanning = false
    private var stopped = false
    private val ops = ArrayDeque<() -> Boolean>()
    private var opBusy = false

    private val session = Hrm600Session()
    private val reassembler = Cobs.Reassembler()
    private var gfdiHandle: Int? = null
    private var pendingBond: BluetoothDevice? = null

    @Volatile var lastBpm: Int? = null
        private set
    @Volatile var lastBalance: Double? = null
        private set

    /** Rolling DFA alpha1 from the strap's RR intervals (aerobic-threshold signal). */
    val dfa = DfaTracker()
    @Volatile var lastDfa: DfaTracker.Result? = null
        private set
    private var lastGfdiBeatNs = 0L
    private val rrDedup = RrDedup()

    private fun feedDfa(rr: List<Int>, bpm: Int?, source: String) {
        dfa.add(rr)?.let { r ->
            lastDfa = r
            log.row(
                "dfa", "alpha1,reliable,zone,beats,artifact_pct,mean_rr_ms,bpm,source",
                r.alpha1?.let { "%.3f".format(Locale.US, it) }, r.reliable, r.zone,
                r.beats, "%.1f".format(Locale.US, r.artifactPct), "%.0f".format(Locale.US, r.meanRrMs), bpm, source,
            )
        }
    }
    @Volatile var state: String = "idle"
        private set
    val handshake: String get() = session.state.name

    /** Speed for the strap's type 23 input, in m/s (GPS when available). */
    fun setSpeed(mps: Double) { session.speedMps = mps }
    fun setGrade(pct: Double) { session.gradePct = pct }

    fun start() = handler.post {
        stopped = false
        context.registerReceiver(bondReceiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), Context.RECEIVER_EXPORTED)
        if (!adapter.isEnabled) { log.event("ble", "Bluetooth is off"); state = "bt off"; return@post }
        val known = macOverride?.let { adapter.getRemoteDevice(it.uppercase(Locale.US)) }
            ?: adapter.bondedDevices.firstOrNull { it.name?.contains("HRM", ignoreCase = true) == true }
        if (known != null) connect(known, auto = false) else scan()
        handler.postDelayed(ticker, 1000)
    }

    fun stop() = handler.post {
        stopped = true
        handler.removeCallbacksAndMessages(null)
        runCatching { context.unregisterReceiver(bondReceiver) }
        stopScan()
        gatt?.disconnect(); gatt?.close(); gatt = null
        state = "stopped"
        thread.quitSafely()
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (stopped) return
            if (gfdiHandle != null) handleSession(session.tick())
            handler.postDelayed(this, 1000)
        }
    }

    // ---- discovery and bonding ------------------------------------------------

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) {
            val name = r.device.name ?: r.scanRecord?.deviceName ?: return
            log.row("scan", "addr,name,rssi", r.device.address, name, r.rssi)
            if (name.contains("HRM", ignoreCase = true)) handler.post {
                if (!scanning) return@post
                log.event("ble", "found $name ${r.device.address} rssi ${r.rssi}")
                stopScan(); connect(r.device, auto = false)
            }
        }
        override fun onScanFailed(code: Int) { log.event("ble", "scan failed $code") }
    }

    private fun scan() {
        state = "scanning"
        log.event("ble", "scanning for HRM (wear the strap, contacts wet; pair mode if never paired)")
        scanning = true
        val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(StrapProtocol.HR_SERVICE)).build())
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        val scanner = adapter.bluetoothLeScanner ?: run { log.event("ble", "no LE scanner (Bluetooth off?)"); return }
        scanner.startScan(filters, settings, scanCb)
        handler.postDelayed({ if (scanning) { stopScan(); log.event("ble", "no HRM found in 60 s; retrying"); scan() } }, 60_000)
    }

    private fun stopScan() {
        if (scanning) { scanning = false; adapter.bluetoothLeScanner?.stopScan(scanCb) }
    }

    /** The strap uses LE Secure Connections, Just Works; Android may show a "Pair?" prompt on the phone. */
    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
            val s = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)
            handler.post {
                log.event("ble", "bond ${d.address} state=$s")
                if (s == BluetoothDevice.BOND_BONDED && pendingBond?.address == d.address) {
                    pendingBond = null; connect(d, auto = false)
                }
            }
        }
    }

    // ---- connection ----------------------------------------------------------

    private fun connect(device: BluetoothDevice, auto: Boolean) {
        if (device.bondState == BluetoothDevice.BOND_NONE && pendingBond == null) {
            state = "bonding"
            log.event("ble", "not bonded: createBond ${device.address} (accept the pairing prompt if one shows)")
            pendingBond = device
            if (device.createBond()) {
                // If bonding stalls, try connecting anyway; an encrypted write also triggers pairing.
                handler.postDelayed({ pendingBond?.let { pendingBond = null; connect(it, auto = false) } }, 30_000)
                return
            }
            pendingBond = null
            log.event("ble", "createBond refused; connecting unbonded")
        }
        state = "connecting"
        log.event("ble", "connect ${device.name} ${device.address} bond=${device.bondState} auto=$auto")
        gatt?.close()
        ops.clear(); opBusy = false
        gfdiHandle = null; session.reset(); reassembler.reset()
        gatt = device.connectGatt(context, auto, callback, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_2M_MASK, handler)
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            log.event("ble", "conn state=$newState status=$status")
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    state = "connected"
                    enqueue { g.requestMtu(517) }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    // A dropout breaks the beat sequence, so the DFA window restarts.
                    state = "disconnected"; lastBpm = null; lastBalance = null; gfdiHandle = null; dfa.reset(); lastDfa = null
                    if (!stopped) {
                        // autoConnect=true lets the stack reconnect when the strap is back in range; the handshake reruns.
                        handler.postDelayed({ if (!stopped) connect(g.device, auto = true) }, 2_000)
                    }
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            log.event("ble", "mtu $mtu status $status")
            done()
            g.setPreferredPhy(BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_OPTION_NO_PREFERRED)
            enqueue { g.discoverServices() }
        }

        override fun onPhyUpdate(g: BluetoothGatt, tx: Int, rx: Int, status: Int) {
            log.event("ble", "phy tx=$tx rx=$rx status=$status")
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            done()
            val list = g.services.joinToString(" ") { it.uuid.toString().substring(0, 8) }
            log.event("ble", "services ($status): $list")
            g.getService(StrapProtocol.HR_SERVICE)?.getCharacteristic(StrapProtocol.HR_MEASUREMENT)
                ?.let { subscribe(g, it) } ?: log.event("ble", "no standard HR service")
            val ml = g.getService(StrapProtocol.ML_SERVICE)
            val rx = ml?.getCharacteristic(StrapProtocol.ML_RX0)
            val tx = ml?.getCharacteristic(StrapProtocol.ML_TX0)
            if (rx == null || tx == null) { log.event("ml", "Multi-Link service not found"); return }
            log.event("ml", "Multi-Link present; registering REALTIME_HR then GFDI")
            subscribe(g, rx)
            write(g, tx, StrapProtocol.register(StrapProtocol.SERVICE_REALTIME_HR))
            write(g, tx, StrapProtocol.register(StrapProtocol.SERVICE_GFDI))
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            log.event("ble", "cccd ${d.characteristic.uuid.toString().substring(4, 8)} status $status")
            done()
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) log.event("ble", "write ${c.uuid.toString().substring(4, 8)} failed status $status")
            done()
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            when (c.uuid) {
                StrapProtocol.HR_MEASUREMENT -> StrapProtocol.parseHr(value)?.let { hr ->
                    lastBpm = hr.bpm
                    log.row("hr", "bpm,rr_ms,contact", hr.bpm, hr.rrMs.joinToString(" "), hr.contact)
                    // 0x2A37 repeats each RR in two notifications ~0.5 s apart, so it only feeds DFA,
                    // de-duplicated, while the per-beat Garmin type 20 stream is not flowing.
                    val now = SystemClock.elapsedRealtimeNanos()
                    val fresh = rrDedup.filter(hr.rrMs, now)
                    if (now - lastGfdiBeatNs > 3_000_000_000L && fresh.isNotEmpty()) feedDfa(fresh, hr.bpm, "2a37")
                }
                else -> onMultiLink(g, value)
            }
        }
    }

    private fun onMultiLink(g: BluetoothGatt, value: ByteArray) {
        // Raw capture first: if the handshake fails, this file is what gets debugged.
        log.row("ml_rx", "hex", StrapProtocol.hex(value))
        when (val m = StrapProtocol.parseMl(value)) {
            is StrapProtocol.MlMessage.RegisterResp -> {
                log.event("ml", "register resp service=${m.service} status=${m.status} handle=0x%02x".format(m.handle))
                if (m.service == StrapProtocol.SERVICE_GFDI && m.status == 0) {
                    gfdiHandle = m.handle; session.reset(); reassembler.reset(); state = "gfdi open"
                }
            }
            is StrapProtocol.MlMessage.Data -> if (m.handle == gfdiHandle) {
                for (frame in reassembler.feed(m.payload)) when (val p = Gfdi.parse(frame)) {
                    is Gfdi.Parsed.Ok -> {
                        log.row("gfdi_rx", "message", p.msg.toString())
                        handleSession(session.onMessage(p.msg))
                    }
                    is Gfdi.Parsed.Bad -> log.event("gfdi", "bad frame (${p.reason}) ${Gfdi.hex(frame)}")
                }
            }
            is StrapProtocol.MlMessage.CloseAllResp -> log.event("ml", "close-all ack")
            is StrapProtocol.MlMessage.Unknown -> log.event("ml", "unparsed ${StrapProtocol.hex(value)}")
        }
    }

    private fun handleSession(outs: List<Hrm600Session.Out>) {
        val g = gatt ?: return
        val tx = g.getService(StrapProtocol.ML_SERVICE)?.getCharacteristic(StrapProtocol.ML_TX0) ?: return
        val h = gfdiHandle ?: return
        for (o in outs) when (o) {
            is Hrm600Session.Out.Send -> {
                if (o.why != "type 23" && o.why != "ack") log.event("gfdi", "send ${o.why}")
                log.row("gfdi_tx", "why,hex", o.why, Gfdi.hex(o.gfdi))
                // OpenRD: COBS frame, then [handle] + up to 19 bytes per write (fits the default 23-byte MTU).
                val enc = Cobs.encode(o.gfdi)
                var i = 0
                while (i < enc.size) {
                    val n = minOf(19, enc.size - i)
                    write(g, tx, byteArrayOf(h.toByte()) + enc.copyOfRange(i, i + n), logIt = false)
                    i += n
                }
            }
            is Hrm600Session.Out.Event -> {
                log.event("gfdi", o.text)
                if (o.text.startsWith("handshake")) state = "gfdi ${session.state.name.lowercase(Locale.US)}"
            }
            is Hrm600Session.Out.Running -> {
                val d = o.d
                lastBalance = d.gctBalanceLeftPct
                log.row(
                    "dynamics",
                    "vo_mm,gct_ms,stance_pct,balance_left_pct,vr_pct,step_len_mm,cadence_spm,steps,walking,speed_mps,dist_m,ssl_hex",
                    d.verticalOscillationMm, d.groundContactMs, d.stanceTimePct, d.gctBalanceLeftPct, d.verticalRatioPct,
                    d.stepLengthMm, d.cadenceSpm, d.stepCount, d.walking, d.speedMps, d.distanceM, d.stepSpeedLossHex,
                )
            }
            is Hrm600Session.Out.HeartRate -> {
                val beat = Hrm600.parseHeartRate(o.raw)
                log.row("gfdi_hr", "bpm,rr_ms,rr_raw,f2,hex", beat.bpm, beat.rrMs, beat.rrRaw, beat.field2, Gfdi.hex(o.raw))
                beat.rrMs?.let { rr ->
                    lastGfdiBeatNs = SystemClock.elapsedRealtimeNanos()
                    feedDfa(listOf(rr), beat.bpm, "gfdi")
                }
            }
        }
    }

    // ---- serialised GATT ops -------------------------------------------------

    private fun subscribe(g: BluetoothGatt, c: BluetoothGattCharacteristic) = enqueue {
        g.setCharacteristicNotification(c, true)
        val d = c.getDescriptor(StrapProtocol.CCCD) ?: return@enqueue false
        g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
    }

    private fun write(g: BluetoothGatt, c: BluetoothGattCharacteristic, v: ByteArray, logIt: Boolean = true) = enqueue {
        if (logIt) log.row("ml_tx", "hex", StrapProtocol.hex(v))
        g.writeCharacteristic(c, v, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
    }

    /** Queue a GATT call that completes in a callback; the lambda returns false if it failed to start. */
    private fun enqueue(op: () -> Boolean) {
        handler.post { ops.addLast(op); next() }
    }

    private fun done() { opBusy = false; next() }

    private fun next() {
        while (!opBusy) {
            val op = ops.pollFirst() ?: return
            opBusy = op()
            if (!opBusy) log.event("ble", "gatt op failed to start")
        }
    }
}
