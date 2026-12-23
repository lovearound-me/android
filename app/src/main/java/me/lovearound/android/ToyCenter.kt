package me.lovearound.android

import android.Manifest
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
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * A toy's messages on the air: a message goes in chunks, each led by one
 * flag byte, 0x01 more follows, 0x00 the last (server docs, "Framing").
 */
object ToyFrames {
    /** A message is at most 4 KB. */
    const val MAX_MESSAGE = 4096
    /** Bluetooth's own limit on one value of a characteristic. */
    const val MAX_VALUE = 512

    /** `room` is what one write holds, the flag byte included. */
    fun split(message: ByteArray, room: Int): List<ByteArray> {
        val body = maxOf(room - 1, 1)
        val chunks = mutableListOf<ByteArray>()
        var at = 0
        do {
            val end = minOf(at + body, message.size)
            chunks += byteArrayOf(if (end < message.size) 1 else 0) + message.copyOfRange(at, end)
            at = end
        } while (at < message.size)
        return chunks
    }

    /** Puts a message together from its chunks; one too long is dropped whole. */
    class Joiner {
        private val incoming = ByteArrayOutputStream()
        private var dropping = false

        /** The whole message once its last chunk came, else null. */
        fun take(chunk: ByteArray): ByteArray? {
            if (chunk.isEmpty()) return null
            if (!dropping) incoming.write(chunk, 1, chunk.size - 1)
            if (incoming.size() > MAX_MESSAGE) {
                incoming.reset()
                dropping = true
            }
            if (chunk[0] != 0.toByte()) return null
            val whole = incoming.toByteArray()
            val dropped = dropping
            reset()
            return if (dropped) null else whole
        }

        /** A half-received message goes with the link. */
        fun reset() {
            incoming.reset()
            dropping = false
        }
    }
}

/**
 * What says that the phone's pairing with a toy went stale: the toy erased
 * its keys and kept its address, and the phone still holds its half and
 * tries the old key (lovearound-me/android#2). Our boards keep their keys on
 * a `forget` and take a new address on a full reset, so this is for other
 * makers' toys and older firmware.
 */
object StaleBond {
    /**
     * How a link drops when the keys don't match, once it was up: HCI
     * authentication failure (0x05), key missing (0x06), MIC failure (0x3D),
     * and Android's catch-all 133 that a refused encryption also ends in.
     */
    val DROPS = setOf(0x05, 0x06, 0x3D, 133)
    /** A touch refused: GATT_INSUFFICIENT_AUTHENTICATION, GATT_INSUFFICIENT_ENCRYPTION, GATT_AUTH_FAIL. */
    val REFUSALS = setOf(5, 15, 137)

    /** A drop of a link that came up with the pairing the phone already had. */
    fun dropped(status: Int, linked: Boolean, bondedAtStart: Boolean): Boolean = linked && bondedAtStart && status in DROPS

    /** A refused touch with the pairing the phone already had; without one, the person turned the pairing down. */
    fun refused(status: Int, bondedAtStart: Boolean): Boolean = bondedAtStart && status in REFUSALS
}

/**
 * Bluetooth: what is near in setup mode, and the link to the Bluetooth-only
 * toys this phone talks for (server docs, "Bluetooth-only toys"). The
 * iPhone app's ToyCenter.swift.
 *
 * One GATT service for every toy, two characteristics, the same typed JSON
 * as on the socket: `rx` phone → toy (write with response), `tx` toy →
 * phone (indicate). Both need an encrypted, bonded link, so Android asks to
 * pair the first time.
 *
 * Android has nothing like the iPhone's notification forwarding: a toy gets
 * a heart only from this app. While the app's process lives, the link
 * comes back by itself whenever the toy is near; a heart that comes with
 * the app closed wakes it (Push.kt), and it connects and writes then.
 *
 * Everything here runs on the main thread.
 */
@SuppressLint("MissingPermission")
/**
 * Whether a device heard nearby belongs in the search. A toy says so with its
 * service, unless it is this phone's already; a board with Wi-Fi with its
 * setup service. The name alone is not enough: a toy that has its phone, this
 * one or another, goes on saying the name, and it is no new board.
 */
internal fun waitsForSetup(toy: Boolean, mine: Boolean, wifiSetup: Boolean) = if (toy) !mine else wifiSetup

class ToyCenter(context: Context, val demo: Boolean) {
    enum class Radio { Unknown, On, Off, NoPermission, Unsupported }

    /**
     * Something in setup mode nearby: a board with Wi-Fi (its name starts
     * with `LoveAround-`) or a toy without (it advertises the service).
     * `id` is its Bluetooth address.
     */
    data class Found(val id: String, val name: String, val rssi: Int, val toy: Boolean) {
        val veryNear: Boolean get() = rssi >= -60
    }

    /** «Отключить» of a toy: whether it heard, and whether the phone's own pairing is gone too. */
    data class Forgot(val heard: Boolean, val unpaired: Boolean)

    companion object {
        val SERVICE: UUID = UUID.fromString("80e80001-eb5b-4050-86c3-f6516f771280")
        val RX: UUID = UUID.fromString("80e80002-eb5b-4050-86c3-f6516f771280")
        val TX: UUID = UUID.fromString("80e80003-eb5b-4050-86c3-f6516f771280")
        val BATTERY_SERVICE: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        val BATTERY_LEVEL: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
        private val CONFIG: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        /** A board in setup mode is named so. */
        const val NAME_PREFIX = "LoveAround-"
        /** Only what is very near shows in the search. */
        const val NEAR_ENOUGH = -75

        /** A link asked for at once comes up within this, or is tried again. */
        const val CONNECT_TIMEOUT = 15_000L
        /** From the link up (or the pairing done) to the toy listening: encryption, services, the subscription. */
        const val SECURE_TIMEOUT = 20_000L
        /** The person has Android's pairing question to answer. */
        const val BOND_TIMEOUT = 60_000L
        /** All of a pairing at most, tries again included. */
        const val PAIR_TIMEOUT = 120_000L

        const val DEMO_BOARD = "00:00:00:00:00:B0"
        const val DEMO_TOY = "00:00:00:00:00:A0"
        val demoToyAbout: JsonObject = buildJsonObject {
            put("proto", 1); put("model", "pulse-band"); put("firmware", "1.0.3")
            put("wants", DemoBoardLink.texts("receive"))
            put("parts", kotlinx.serialization.json.JsonArray(listOf(
                buildJsonObject { put("id", "buzz"); put("kind", "vibration"); put("settings", DemoBoardLink.texts("on", "strength", "pattern")) },
                buildJsonObject { put("id", "led"); put("kind", "light"); put("settings", DemoBoardLink.texts("on", "color", "duration")) },
            )))
        }

        private const val PREFS = "toys"
        // It holds the application's own context, which lives as long as the process.
        @SuppressLint("StaticFieldLeak")
        private var shared: ToyCenter? = null

        /** The real one: one for the process, whichever model talks to it. */
        fun shared(context: Context): ToyCenter = shared ?: ToyCenter(context.applicationContext, demo = false).also { shared = it }

        /** This phone has toys to talk for: asked before anything is started for a heart with the app closed. */
        fun hasToys(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("known", null)?.let { it.length > 2 } == true

        /** What Android asks the person for before the search: Bluetooth itself on 12 and newer, location before. */
        val permissions: Array<String>
            get() = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

        fun permitted(context: Context): Boolean =
            permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

        /** Enough to keep a toy's link, without the search: nothing to ask for before Android 12. */
        private fun mayConnect(context: Context): Boolean = Build.VERSION.SDK_INT < 31 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    }

    private val context = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val prefs = this.context.getSharedPreferences(if (demo) "toys-demo" else PREFS, Context.MODE_PRIVATE)
    private val adapter: BluetoothAdapter? by lazy { this.context.getSystemService(BluetoothManager::class.java)?.adapter }

    var radio by mutableStateOf(Radio.Unknown); private set
    var found by mutableStateOf<List<Found>>(emptyList()); private set
    /** The toys connected right now, by device id. */
    var near by mutableStateOf<Set<String>>(emptySet()); private set

    /** The toy told what it is made of (at every connect). */
    var onAbout: (device: String, about: JsonObject) -> Unit = { _, _ -> }
    /** The link is up and the toy listens: time to write its settings. */
    var onNear: (device: String) -> Unit = {}
    var onApplied: (device: String, rev: String) -> Unit = { _, _ -> }
    var onBattery: (device: String, level: Int) -> Unit = { _, _ -> }
    var onPress: (device: String, part: String, gesture: String) -> Unit = { _, _, _ -> }
    /** A heart from a toy with a screen, to whoever it picked: a signal's `to`. */
    var onSignal: (device: String, to: JsonElement) -> Unit = { _, _ -> }

    /** The search page is open. */
    private var scanning = false
    /** Android is searching for us right now. */
    private var scanStarted = false
    private var listening = false
    /** By Bluetooth address. */
    private val peers = mutableMapOf<String, Peer>()
    /** What the search heard, by address: the device itself and the setup service it advertises. */
    private val hits = mutableMapOf<String, Pair<BluetoothDevice, String?>>()
    /** When each of `found` was last heard, by address. */
    private val heardAt = mutableMapOf<String, Long>()
    /** Hearts waiting for a toy's link to come up: device id → until when. */
    private val hearts = mutableMapOf<String, Long>()
    /** What to call once no heart waits any more. */
    private var afterHearts: (() -> Unit)? = null

    enum class Phase { Connecting, Securing, Bonding }

    /** The phone's pairing with a toy is stale: healed once in `pair`, else said to the person. */
    private object StalePairing : Exception()

    private sealed class Op {
        class Describe(val descriptor: BluetoothGattDescriptor, val value: ByteArray) : Op()
        class Read(val characteristic: BluetoothGattCharacteristic) : Op()
        class Write(val value: ByteArray) : Op()
    }

    /** A toy's link: its characteristics, the message being put together, what waits to go. */
    private inner class Peer(val device: BluetoothDevice) {
        var gatt: BluetoothGatt? = null
        /** The account's device it is, once adopted. */
        var deviceId: String? = null
        var rx: BluetoothGattCharacteristic? = null
        var ready = false
        var mtu = 23
        val joiner = ToyFrames.Joiner()
        /** Android does one GATT thing at a time: the rest waits here. */
        val ops = ArrayDeque<Op>()
        var busy = false
        var about: JsonObject? = null
        var waiting: CompletableDeferred<JsonObject>? = null
        /** Links that failed in a row: the next try waits longer. */
        var fails = 0
        /** This link came up (the toy answered), whatever happened after. */
        var linked = false
        /** The phone held a pairing with the toy when this link was asked for. */
        var bondedAtStart = false
        /** What the link is waiting for, while the watchdog runs. */
        var phase = Phase.Connecting
        /** Ends a link that hangs in one of its steps. */
        val watchdog = Runnable { timedOut(this@Peer) }

        fun close() {
            handler.removeCallbacks(watchdog)
            val old = gatt ?: return
            gatt = null
            runCatching { old.disconnect() }
            runCatching { old.close() }
        }
    }

    // Which toys are this phone's

    /**
     * Device id → the toy's Bluetooth address. A toy bonds with one phone,
     * so the other phones of the account have no entry for it.
     */
    private var known: Map<String, String>
        get() = knownNow ?: (prefs.getString("known", null)?.let {
            runCatching { json.parseToJsonElement(it).jsonObject.mapValues { e -> e.value.asText ?: "" } }.getOrNull()
        } ?: emptyMap()).also { knownNow = it }
        set(value) {
            knownNow = value
            prefs.edit().putString("known", JsonObject(value.mapValues { JsonPrimitive(it.value) }).toString()).apply()
        }
    /** As last read or written: asked at every draw of a card and every packet of a search. */
    private var knownNow: Map<String, String>? = null

    fun isMine(device: String): Boolean = demo || known[device] != null

    /** At launch: with a toy of this phone's, the link comes back by itself whenever it is near. */
    fun start() {
        if (demo || known.isEmpty()) return
        power()
    }

    /** Looks at the radio and starts listening to it; false when there is nothing to work with. */
    private fun power(): Boolean {
        if (demo) return false
        refreshRadio()
        if (radio == Radio.Unsupported) return false
        if (!listening) {
            listening = true
            val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED).apply { addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED) }
            // Both come from Android itself, which reaches a receiver that is not exported.
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        if (radio == Radio.On) reconnect()
        return radio == Radio.On
    }

    /** After Android's question was answered, or on coming back from its settings. */
    fun refreshRadio() {
        if (demo) return
        val before = radio
        radio = when {
            adapter == null || !context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) -> Radio.Unsupported
            !mayConnect(context) || (scanning && !permitted(context)) -> Radio.NoPermission
            adapter?.isEnabled == true -> Radio.On
            else -> Radio.Off
        }
        if (radio == Radio.On && before != Radio.On) {
            reconnect()
            scan()
        }
        if (radio != Radio.On) near = emptySet()
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0) == BluetoothAdapter.STATE_OFF) {
                        // The search went with the radio.
                        scanStarted = false
                        for (peer in peers.values) lost(peer, failed = true, again = false)
                    }
                    refreshRadio()
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val device = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    val peer = peers[device?.address ?: return] ?: return
                    if (peer.gatt == null) return
                    when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)) {
                        BluetoothDevice.BOND_BONDING -> if (!peer.ready) arm(peer, Phase.Bonding, BOND_TIMEOUT)
                        // Paired: now the toy lets the phone in.
                        BluetoothDevice.BOND_BONDED -> if (!peer.ready && peer.rx == null) {
                            arm(peer, Phase.Securing, SECURE_TIMEOUT)
                            runCatching { peer.gatt?.discoverServices() }
                        }
                        BluetoothDevice.BOND_NONE -> if (!peer.ready) {
                            when (intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, 0)) {
                                // The person turned the pairing down, or the toy did.
                                BluetoothDevice.BOND_BONDING -> lost(peer, failed = true, again = false)
                                // Android dropped a pairing the toy no longer knows.
                                BluetoothDevice.BOND_BONDED -> if (peer.waiting != null) lost(peer, failed = true, again = false, stale = true)
                            }
                        }
                    }
                }
            }
        }
    }

    /** Signed out, or the account deleted: this app lets go of its toys. */
    fun reset() {
        for (peer in peers.values) peer.close()
        peers.clear()
        hearts.clear()
        near = emptySet()
        if (!demo) known = emptyMap()
    }

    // The search

    fun search() {
        found = emptyList()
        if (demo) {
            radio = Radio.On
            handler.postDelayed({
                found = listOf(Found(DEMO_BOARD, DemoBoardLink.NAME, -48, toy = false),
                    Found(DEMO_TOY, Demo.said("Браслет «Пульс»", "Pulse band"), -66, toy = true))
            }, 900)
            return
        }
        scanning = true
        power()
        refreshRadio()
        scan()
        handler.removeCallbacks(pruning)
        handler.postDelayed(pruning, 2000)
    }

    fun stopSearch() {
        if (!scanning) return
        scanning = false
        handler.removeCallbacks(pruning)
        if (!scanStarted) return
        scanStarted = false
        if (adapter?.isEnabled == true) runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
    }

    /**
     * Started once and left running: Android gives an app five starts in
     * thirty seconds and silently finds nothing after that.
     */
    private fun scan() {
        if (!scanning || scanStarted || radio != Radio.On) return
        val scanner = adapter?.bluetoothLeScanner ?: return
        scanStarted = runCatching {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback)
            true
        }.getOrDefault(false)
    }

    /** What stopped advertising (set up by someone, out of setup mode, carried away) leaves the list. */
    private val pruning = object : Runnable {
        override fun run() {
            val fresh = found.filter { System.currentTimeMillis() - (heardAt[it.id] ?: 0) < 8000 }
            if (fresh.size != found.size) found = fresh
            handler.postDelayed(this, 2000)
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanFailed(errorCode: Int) {
            // The next look at the radio (the page coming back) tries again.
            if (errorCode != SCAN_FAILED_ALREADY_STARTED) scanStarted = false
        }

        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!scanning || result.rssi < NEAR_ENOUGH) return
            val record = result.scanRecord
            val services = record?.serviceUuids ?: emptyList()
            val name = record?.deviceName ?: runCatching { result.device.name }.getOrNull() ?: ""
            val toy = ParcelUuid(SERVICE) in services
            if (!toy && !name.startsWith(NAME_PREFIX)) return
            val address = result.device.address
            // A packet without the setup service doesn't take away the one heard before.
            val setup = services.firstOrNull { it.uuid != SERVICE }?.toString() ?: hits[address]?.second
            if (!waitsForSetup(toy, mine = address in known.values, wifiSetup = setup != null)) return
            hits[address] = result.device to setup
            heardAt[address] = System.currentTimeMillis()
            val entry = Found(address, name.ifEmpty { "Love Around" }, result.rssi, toy)
            val i = found.indexOfFirst { it.id == address }
            if (i < 0) {
                found = found + entry
            } else if (found[i].name != entry.name || found[i].veryNear != entry.veryNear || found[i].toy != toy) {
                // The list doesn't jump with every packet: only a real change.
                found = found.toMutableList().also { it[i] = entry }
            }
        }
    }

    /** A board the search heard: the device and its setup service, for `EspBoardLink`. */
    fun board(id: String): Pair<BluetoothDevice, String>? = hits[id]?.let { (device, service) -> service?.let { device to it } }

    // A toy's link

    /**
     * Connects, lets Android pair, and waits for the toy's `about`. A
     * pairing the phone still has is tried first: a toy removed in this app
     * keeps its keys (a soft `forget`), so it works and Android asks nothing.
     * One the toy no longer knows is dropped and made anew, once; where
     * Android won't let go of it, `StalePairing` sends the person to its
     * Bluetooth settings.
     */
    suspend fun pair(id: String): JsonObject {
        if (demo) {
            delay(800)
            return demoToyAbout
        }
        val device = hits[id]?.first ?: throw SetupError.NotFound
        if (radio != Radio.On) throw SetupError.Pairing
        val peer = peers.getOrPut(id) { Peer(device) }
        peer.about?.let { if (peer.ready) return it }
        for (round in 0..1) {
            try {
                return link(peer)
            } catch (e: StalePairing) {
                if (round == 1 || !clearBond(peer.device)) break
            }
        }
        if (peer.deviceId == null) drop(id)
        throw SetupError.StalePairing
    }

    /** One try of `pair`: `StalePairing` when the toy turned the phone's old key down. */
    private suspend fun link(peer: Peer): JsonObject {
        peer.waiting?.completeExceptionally(SetupError.Pairing)
        val waiting = CompletableDeferred<JsonObject>()
        peer.waiting = waiting
        peer.fails = 0
        if (peer.ready) write(buildJsonObject { put("type", "about") }, peer)
        else connect(peer, auto = false)
        // Every step has its own watchdog; this is the end of all of them.
        val about = withTimeoutOrNull(PAIR_TIMEOUT) { waiting.await() }
        if (about == null) {
            if (peer.waiting === waiting) peer.waiting = null
            if (peer.deviceId == null) drop(peer.device.address)
            throw SetupError.Pairing
        }
        return about
    }

    /** The phone's half of a stale pairing taken away; true once Android says there is none. */
    private suspend fun clearBond(device: BluetoothDevice): Boolean {
        if (!bonded(device)) return true
        if (!unpair(device)) return false
        repeat(25) {
            delay(200)
            if (!bonded(device)) {
                // Android's own bookkeeping lags the broadcast a little.
                delay(500)
                return true
            }
        }
        return false
    }

    private fun bonded(device: BluetoothDevice): Boolean = runCatching { device.bondState }.getOrNull() == BluetoothDevice.BOND_BONDED

    /** The toy is in the account now: this phone keeps its link. */
    fun adopt(id: String, device: String) {
        if (demo) {
            near = near + device
            return
        }
        known = known + (device to id)
        val peer = peers[id] ?: return
        peer.deviceId = device
        if (peer.ready) near = near + device
    }

    /** A setup that was given up: let go of the link. */
    fun drop(id: String) {
        val peer = peers.remove(id) ?: return
        peer.waiting?.completeExceptionally(SetupError.Pairing)
        peer.waiting = null
        peer.close()
    }

    /** Writes a message to the toy; false when it isn't near. */
    fun send(message: JsonObject, device: String): Boolean {
        if (demo) {
            // The made-up toy applies its settings at once.
            val rev = message["rev"].asText
            if (message["type"].asText == "settings" && rev != null) handler.postDelayed({ onApplied(device, rev) }, 300)
            return true
        }
        val peer = peers.values.firstOrNull { it.deviceId == device } ?: return false
        return write(message, peer)
    }

    private fun write(message: JsonObject, peer: Peer): Boolean {
        if (!peer.ready || peer.rx == null) return false
        val data = message.toString().toByteArray()
        if (data.size > ToyFrames.MAX_MESSAGE) return false
        // One flag byte, then as much of the JSON as a write holds: what the
        // link carries, and never more than a characteristic's value can be
        // (Android 14 and newer ask every toy for 517).
        for (chunk in ToyFrames.split(data, minOf(peer.mtu - 3, ToyFrames.MAX_VALUE))) peer.ops += Op.Write(chunk)
        pump(peer)
        return true
    }

    /**
     * «Отключить»: the toy erases the account and its values, if it is
     * near. A toy that heard keeps its keys (`forget` is soft, server docs
     * "Bonding and forget"), so the phone keeps its half too, and this phone
     * adds it again with no question; another phone pairs anew in setup
     * mode. One that didn't hear is to be reset by hand, which erases its
     * keys: then the phone forgets its own half where Android lets an app.
     */
    fun forget(device: String): Forgot {
        val heard = send(buildJsonObject { put("type", "forget") }, device)
        if (demo) {
            near = near - device
            return Forgot(heard, unpaired = !heard)
        }
        val address = known[device]
        known = known - device
        near = near - device
        hearts.remove(device)
        val peer = address?.let { peers[it] }
        peer?.deviceId = null
        val remote = peer?.device ?: address?.let { runCatching { adapter?.getRemoteDevice(it) }.getOrNull() }
        // After the write went out.
        handler.postDelayed({
            address?.let { drop(it) }
            if (!heard) remote?.let { unpair(it) }
        }, 1500)
        return Forgot(heard, unpaired = !heard && (remote == null || !bonded(remote) || removeBond != null))
    }

    /**
     * A heart for this phone's toys, the given ones or all of them: written
     * at once to those near; for the others a link is tried, and the heart
     * goes if it comes up within `wait`. `done` once there is nothing left
     * to wait for. For a heart that came with the app closed.
     */
    fun heart(devices: Collection<String>?, wait: Long, done: () -> Unit) {
        val mine = known
        val targets = mine.keys.filter { devices == null || it in devices }
        if (demo || targets.isEmpty() || !power()) {
            done()
            return
        }
        // The one before this is not waited for any longer.
        afterHearts?.invoke()
        hearts.clear()
        var called = false
        val finish = {
            if (!called) {
                called = true
                afterHearts = null
                done()
            }
        }
        afterHearts = finish
        val event = heartEvent()
        for (device in targets) {
            if (send(event, device)) continue
            val address = mine[device] ?: continue
            // Straight away, not whenever Android next hears the toy.
            val peer = peer(address, device) ?: continue
            hearts[device] = System.currentTimeMillis() + wait
            connect(peer, auto = false)
        }
        // A little longer than the last write takes to go out.
        handler.postDelayed(finish, if (hearts.isEmpty()) 700 else wait + 700)
    }

    fun heartEvent(): JsonObject = buildJsonObject {
        put("type", "event")
        put("event", buildJsonObject { put("type", "signal"); put("v", 1) })
    }

    private fun peer(address: String, device: String): Peer? {
        peers[address]?.let { it.deviceId = device; return it }
        val remote = runCatching { adapter?.getRemoteDevice(address) }.getOrNull() ?: return null
        return Peer(remote).also { it.deviceId = device; peers[address] = it }
    }

    private fun reconnect() {
        if (radio != Radio.On) return
        for ((device, address) in known) {
            val peer = peer(address, device) ?: continue
            // Never times out: the link comes up whenever the toy is near.
            if (peer.gatt == null) connect(peer, auto = true)
        }
    }

    private fun connect(peer: Peer, auto: Boolean) {
        if (!mayConnect(context) || adapter?.isEnabled != true) return
        peer.close()
        peer.rx = null
        peer.ready = false
        peer.linked = false
        peer.bondedAtStart = bonded(peer.device)
        peer.gatt = runCatching {
            peer.device.connectGatt(context, auto, Link(peer), BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler)
        }.getOrNull()
        // One asked for by the toy's own coming near never times out.
        if (peer.gatt != null && !auto) arm(peer, Phase.Connecting, CONNECT_TIMEOUT)
        // Not even started: a pairing that waits on it is not kept waiting.
        if (peer.gatt == null && !auto && peer.waiting != null) handler.post { if (peer.gatt == null) lost(peer, failed = true, again = false) }
    }

    /** The next step of a link has `ms` to happen, or the link is given up. */
    private fun arm(peer: Peer, phase: Phase, ms: Long) {
        handler.removeCallbacks(peer.watchdog)
        peer.phase = phase
        handler.postDelayed(peer.watchdog, ms)
    }

    private fun disarm(peer: Peer) = handler.removeCallbacks(peer.watchdog)

    /**
     * A step that never ended. Encryption that hangs with the pairing the
     * phone already had is the toy not knowing that key: some phones never
     * say it any other way.
     */
    private fun timedOut(peer: Peer) {
        if (peer.gatt == null || peer.ready) return
        lost(peer, failed = true, stale = peer.phase == Phase.Securing && peer.bondedAtStart)
    }

    private val removeBond = runCatching { BluetoothDevice::class.java.getMethod("removeBond") }.getOrNull()

    /** Android has no public way for an app to unpair; this one mostly works, and where it doesn't the person is told. */
    private fun unpair(device: BluetoothDevice): Boolean = runCatching { removeBond?.invoke(device) == true }.getOrDefault(false)

    private fun pump(peer: Peer) {
        if (peer.busy) return
        val gatt = peer.gatt ?: return
        val op = peer.ops.removeFirstOrNull() ?: return
        val started = runCatching {
            when (op) {
                is Op.Describe ->
                    if (Build.VERSION.SDK_INT >= 33) gatt.writeDescriptor(op.descriptor, op.value) == BluetoothStatusCodes.SUCCESS
                    else @Suppress("DEPRECATION") {
                        op.descriptor.value = op.value
                        gatt.writeDescriptor(op.descriptor)
                    }
                is Op.Read -> gatt.readCharacteristic(op.characteristic)
                is Op.Write -> {
                    val rx = peer.rx ?: return@runCatching false
                    if (Build.VERSION.SDK_INT >= 33) {
                        gatt.writeCharacteristic(rx, op.value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
                    } else @Suppress("DEPRECATION") {
                        rx.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        rx.value = op.value
                        gatt.writeCharacteristic(rx)
                    }
                }
            }
        }.getOrDefault(false)
        if (started) {
            peer.busy = true
        } else {
            // The rest of a message that didn't go is no use.
            if (op is Op.Write) peer.ops.removeAll { it is Op.Write }
            // Without the toy's own channel the link is no use: from the start.
            if (op is Op.Describe && op.descriptor.characteristic.uuid == TX) {
                lost(peer, failed = true)
                return
            }
            pump(peer)
        }
    }

    private fun done(peer: Peer) {
        peer.busy = false
        pump(peer)
    }

    private fun becameReady(peer: Peer) {
        disarm(peer)
        peer.ready = true
        peer.fails = 0
        peer.deviceId?.let { device ->
            near = near + device
            // A heart that was waiting for this link goes first: Android may
            // stop the app before the settings behind it are written.
            hearts.remove(device)?.let { until -> if (System.currentTimeMillis() < until) write(heartEvent(), peer) }
            if (hearts.isEmpty()) afterHearts?.let { handler.postDelayed(it, 700) }
            onNear(device)
        }
        // The toy says `about` by itself on a subscribe; one that kept quiet is asked.
        handler.postDelayed({
            if (peer.ready && peer.about == null) write(buildJsonObject { put("type", "about") }, peer)
        }, 3000)
    }

    private fun handle(peer: Peer, message: JsonObject) {
        when (message["type"].asText) {
            "about" -> {
                val about = JsonObject(message - "type")
                peer.about = about
                peer.waiting?.let {
                    peer.waiting = null
                    it.complete(about)
                }
                peer.deviceId?.let { onAbout(it, about) }
            }
            "applied" -> {
                val device = peer.deviceId ?: return
                message["rev"].asText?.let { onApplied(device, it) }
            }
            "press" -> {
                val device = peer.deviceId ?: return
                val part = message["part"].asText ?: return
                val gesture = message["gesture"].asText ?: return
                onPress(device, part, gesture)
            }
            "signal" -> {
                val device = peer.deviceId ?: return
                message["to"]?.let { onSignal(device, it) }
            }
            // Unknown types are skipped, so a newer toy works with this app.
        }
    }

    /**
     * The link is gone, or never came up. `failed` ends a pairing that
     * waits on it; `again` tries it anew, a toy of this phone's for as
     * long as it is one. `stale`: the toy turned the phone's old key down,
     * which no try again mends; a pairing that waits gets `StalePairing`.
     */
    private fun lost(peer: Peer, failed: Boolean, again: Boolean = true, stale: Boolean = false) {
        disarm(peer)
        peer.joiner.reset()
        peer.ops.clear()
        peer.busy = false
        peer.ready = false
        peer.rx = null
        peer.close()
        peer.fails += 1
        val waiting = peer.waiting
        if (waiting != null) {
            if (stale) {
                peer.waiting = null
                waiting.completeExceptionally(StalePairing)
            // Android now and then fails the first try of a link.
            } else if (again && peer.fails < 3 && radio == Radio.On) {
                handler.postDelayed({ if (peer.waiting === waiting && peer.gatt == null) connect(peer, auto = false) }, 600)
                return
            } else if (failed) {
                peer.waiting = null
                waiting.completeExceptionally(SetupError.Pairing)
            }
        }
        val device = peer.deviceId ?: return
        near = near - device
        if (!again) return
        val wait = minOf(1000L shl minOf(peer.fails - 1, 5), 30_000L)
        handler.postDelayed({
            if (known[device] != null && peer.gatt == null && radio == Radio.On) connect(peer, auto = true)
        }, wait)
    }

    private inner class Link(val peer: Peer) : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (gatt !== peer.gatt) return
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                peer.mtu = 23
                peer.linked = true
                arm(peer, Phase.Securing, SECURE_TIMEOUT)
                if (runCatching { gatt.requestMtu(247) }.getOrDefault(false) != true) secure(gatt)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                // Right after encryption, or with the pairing gone from under it.
                val stale = !peer.ready && (StaleBond.dropped(status, peer.linked, peer.bondedAtStart) ||
                    (peer.linked && peer.bondedAtStart && !bonded(peer.device)))
                lost(peer, failed = true, stale = stale)
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (gatt !== peer.gatt) return
            if (status == BluetoothGatt.GATT_SUCCESS) peer.mtu = mtu
            secure(gatt)
        }

        /** Paired first, then the services: both characteristics need the bond. */
        private fun secure(gatt: BluetoothGatt) {
            when (runCatching { peer.device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE)) {
                BluetoothDevice.BOND_BONDED -> gatt.discoverServices()
                // The receiver goes on from here.
                BluetoothDevice.BOND_BONDING -> arm(peer, Phase.Bonding, BOND_TIMEOUT)
                // Android asks the person; if it won't even start, the first touch of a characteristic does it.
                else -> if (runCatching { peer.device.createBond() }.getOrDefault(false) != true) gatt.discoverServices()
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (gatt !== peer.gatt || peer.rx != null) return
            val service = gatt.getService(SERVICE)
            val rx = service?.getCharacteristic(RX)
            val tx = service?.getCharacteristic(TX)
            val config = tx?.getDescriptor(CONFIG)
            if (status != BluetoothGatt.GATT_SUCCESS || rx == null || tx == null || config == null) {
                lost(peer, failed = true)
                return
            }
            peer.rx = rx
            gatt.setCharacteristicNotification(tx, true)
            peer.ops += Op.Describe(config, BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)
            gatt.getService(BATTERY_SERVICE)?.getCharacteristic(BATTERY_LEVEL)?.let { level ->
                peer.ops += Op.Read(level)
                level.getDescriptor(CONFIG)?.let {
                    gatt.setCharacteristicNotification(level, true)
                    peer.ops += Op.Describe(it, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                }
            }
            pump(peer)
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (gatt !== peer.gatt) return
            if (descriptor.characteristic.uuid == TX) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    // Not the bonded phone, or the pairing was turned down;
                    // with the phone's old pairing, the toy doesn't know it.
                    lost(peer, failed = true, again = peer.deviceId != null, stale = StaleBond.refused(status, peer.bondedAtStart))
                    return
                }
                becameReady(peer)
            }
            done(peer)
        }

        @Deprecated("Android 12 and older call this one")
        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            @Suppress("DEPRECATION")
            read(gatt, characteristic, characteristic.value ?: ByteArray(0), status)
        }

        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            read(gatt, characteristic, value, status)
        }

        private fun read(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            if (gatt !== peer.gatt) return
            if (status == BluetoothGatt.GATT_SUCCESS) changed(characteristic, value)
            done(peer)
        }

        @Deprecated("Android 12 and older call this one")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            if (gatt === peer.gatt) changed(characteristic, characteristic.value ?: ByteArray(0))
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (gatt === peer.gatt) changed(characteristic, value)
        }

        private fun changed(characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (value.isEmpty()) return
            if (characteristic.uuid == BATTERY_LEVEL) {
                peer.deviceId?.let { onBattery(it, minOf(value[0].toInt() and 0xFF, 100)) }
                return
            }
            if (characteristic.uuid != TX) return
            val whole = peer.joiner.take(value) ?: return
            val message = runCatching { json.parseToJsonElement(String(whole, Charsets.UTF_8)).jsonObject }.getOrNull() ?: return
            handle(peer, message)
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (gatt !== peer.gatt) return
            // The rest of a message that didn't go is no use.
            if (status != BluetoothGatt.GATT_SUCCESS) peer.ops.removeAll { it is Op.Write }
            done(peer)
        }
    }

    // Made up

    /** A demo's toys are always near. */
    fun demoNear(devices: List<String>) {
        near = devices.toSet()
    }
}
