package me.lovearound.android

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.Context
import com.espressif.provisioning.DeviceConnectionEvent
import com.espressif.provisioning.ESPConstants
import com.espressif.provisioning.ESPDevice
import com.espressif.provisioning.WiFiAccessPoint
import com.espressif.provisioning.listeners.ProvisionListener
import com.espressif.provisioning.listeners.ResponseListener
import com.espressif.provisioning.listeners.WiFiScanListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import java.util.ArrayList

/** A Wi-Fi network as the board itself sees it. */
data class WifiNetwork(
    val ssid: String,
    /** dBm, as the board measured it. */
    val rssi: Int,
    val secured: Boolean,
) {
    /** 1–4, for the bars. */
    val bars: Int get() = if (rssi >= -55) 4 else if (rssi >= -67) 3 else if (rssi >= -78) 2 else 1
}

/** Why a setup over Bluetooth stopped, in words for the person. */
sealed class SetupError : Exception() {
    data object NotFound : SetupError()
    data object Connection : SetupError()
    data object About : SetupError()
    data object WrongPassword : SetupError()
    data object NetworkNotFound : SetupError()
    data object Wifi : SetupError()
    data object Token : SetupError()
    data object NeverOnline : SetupError()
    data object Pairing : SetupError()
    /**
     * The phone still holds a pairing the device has forgotten, and Android
     * wouldn't let the app drop it: the person does it in its settings.
     */
    data object StalePairing : SetupError()

    override val message: String
        get() = when (this) {
            NotFound -> tr("Устройство пропало. Проверь, что оно ещё мигает, и поднеси телефон ближе.")
            Connection -> tr("Связь по Bluetooth оборвалась. Поднеси телефон ближе и попробуй ещё раз.")
            About -> tr("Устройство не рассказало о себе. Похоже, у него старая прошивка.")
            WrongPassword -> tr("Пароль не подошёл. Проверь его и попробуй ещё раз.")
            NetworkNotFound -> tr("Устройство не нашло эту сеть. Проверь название: нужна сеть 2,4 ГГц.")
            Wifi -> tr("Устройство не смогло подключиться к Wi-Fi. Попробуй ещё раз.")
            Token -> tr("Не получилось передать устройству его ключ. В аккаунте ничего не осталось, попробуй ещё раз.")
            NeverOnline -> tr("Устройство подключилось к Wi-Fi, но не вышло на связь с сервером. В аккаунте ничего не осталось, попробуй ещё раз.")
            Pairing -> tr("Не получилось связаться с игрушкой. Проверь, что она в режиме настройки, и согласись на запрос телефона о сопряжении.")
            StalePairing -> tr("Телефон помнит старое сопряжение с этим устройством, а оно его уже забыло. Удали устройство в Настройках → Bluetooth и попробуй снова.")
        }
}

/**
 * A board in setup mode, over Bluetooth: Espressif's Wi-Fi provisioning
 * with two endpoints of ours. The order is the server's docs' ("Setup over
 * Bluetooth"): about → confirm → Wi-Fi → the token.
 */
interface BoardLink {
    suspend fun connect()
    /** The board's `about`, from its `lovearound-about` endpoint. */
    suspend fun about(): JsonObject
    /** The networks the board sees: 2.4 GHz only, such boards catch no other. */
    suspend fun networks(): List<WifiNetwork>
    /** Sends the name and password and waits until the board says it joined. */
    suspend fun join(ssid: String, password: String)
    /**
     * The device token, to its `lovearound-token` endpoint. Throws `Token`
     * when the board said no, `Connection` when its answer never came.
     */
    suspend fun send(token: String)
    /**
     * Through this phone from now on: `{"link":"phone"}`, to the same
     * `lovearound-token` endpoint. The board restarts as a Bluetooth toy.
     */
    suspend fun sendPhoneLink()
    fun close()
}

/**
 * What a board in setup mode asks of the phone before it talks (Security
 * 2, SRP). Until boards have codes of their own, every board has this same
 * public pair: it keeps the link encrypted, it does not tell boards apart.
 * Later the password is the board's code, typed or scanned: these two
 * strings are the one place to change then.
 */
object BoardKey {
    const val USERNAME = "lovearound"
    const val PASSWORD = "lovearound"
}

/**
 * The real one: Espressif's provisioning library
 * (github.com/espressif/esp-idf-provisioning-android), BLE transport,
 * Security 2 with `BoardKey`. The phone and the board agree on a key over
 * the air, so the Wi-Fi password and the token travel encrypted.
 */
@SuppressLint("MissingPermission")
class EspBoardLink(
    private val context: Context,
    private val board: BluetoothDevice,
    /** The setup service the board advertises. */
    private val service: String,
) : BoardLink {
    private var device: ESPDevice? = null
    /** Read by the library's bus on whichever thread it posts from. */
    @Volatile private var connected: CompletableDeferred<Boolean>? = null

    /** The library says so on its bus when the link is up, or failed. */
    @Subscribe
    @Suppress("unused")
    fun onEvent(event: DeviceConnectionEvent) {
        when (event.eventType) {
            ESPConstants.EVENT_DEVICE_CONNECTED -> connected?.complete(true)
            ESPConstants.EVENT_DEVICE_CONNECTION_FAILED, ESPConstants.EVENT_DEVICE_DISCONNECTED -> connected?.complete(false)
        }
    }

    override suspend fun connect() {
        val esp = ESPDevice(context.applicationContext, ESPConstants.TransportType.TRANSPORT_BLE, ESPConstants.SecurityType.SECURITY_2)
        // Both set here. The library takes the scheme from what the board
        // says of itself, and these serve a Security 1 board as well.
        esp.userName = BoardKey.USERNAME
        esp.proofOfPossession = BoardKey.PASSWORD
        device = esp
        // Android now and then fails the first try of a link (status 133).
        for (attempt in 0..1) {
            val waiting = CompletableDeferred<Boolean>()
            connected = waiting
            if (!EventBus.getDefault().isRegistered(this)) EventBus.getDefault().register(this)
            try {
                esp.connectBLEDevice(board, service)
            } catch (e: Exception) {
                throw SetupError.Connection
            }
            if (withTimeoutOrNull(20_000) { waiting.await() } == true) {
                connected = null
                return
            }
            runCatching { esp.disconnectDevice() }
            delay(600)
        }
        close()
        throw SetupError.Connection
    }

    override suspend fun about(): JsonObject {
        val data = send("lovearound-about", "{}".toByteArray(), SetupError.About)
        val about = try { json.parseToJsonElement(String(data, Charsets.UTF_8)).jsonObject } catch (e: Exception) { throw SetupError.About }
        if (about["parts"] == null) throw SetupError.About
        return JsonObject(about - "type")
    }

    override suspend fun networks(): List<WifiNetwork> {
        val esp = device ?: throw SetupError.Connection
        val done = CompletableDeferred<List<WiFiAccessPoint>>()
        esp.scanNetworks(object : WiFiScanListener {
            override fun onWifiListReceived(wifiList: ArrayList<WiFiAccessPoint>?) { done.complete(wifiList ?: emptyList()) }
            override fun onWiFiScanFailed(e: Exception?) { done.complete(emptyList()) }
        })
        val seen = withTimeoutOrNull(40_000) { done.await() } ?: emptyList()
        // One row per name, the strongest of its access points.
        val best = mutableMapOf<String, WifiNetwork>()
        for (network in seen) {
            val ssid = network.wifiName ?: continue
            if (ssid.isEmpty()) continue
            val row = WifiNetwork(ssid, network.rssi, network.security != ESPConstants.WIFI_OPEN.toInt())
            val old = best[ssid]
            if (old == null || old.rssi < row.rssi) best[ssid] = row
        }
        return best.values.sortedWith(compareByDescending<WifiNetwork> { it.rssi }.thenBy { it.ssid })
    }

    override suspend fun join(ssid: String, password: String) {
        val esp = device ?: throw SetupError.Connection
        val done = CompletableDeferred<SetupError?>()
        esp.provision(ssid, password, object : ProvisionListener {
            override fun createSessionFailed(e: Exception?) { done.complete(SetupError.Connection) }
            override fun wifiConfigSent() {}
            override fun wifiConfigFailed(e: Exception?) { done.complete(SetupError.Connection) }
            // The board is trying; success or a failure follows.
            override fun wifiConfigApplied() {}
            override fun wifiConfigApplyFailed(e: Exception?) { done.complete(SetupError.Connection) }
            override fun provisioningFailedFromDevice(failureReason: ESPConstants.ProvisionFailureReason?) {
                done.complete(when (failureReason) {
                    ESPConstants.ProvisionFailureReason.AUTH_FAILED -> SetupError.WrongPassword
                    ESPConstants.ProvisionFailureReason.NETWORK_NOT_FOUND -> SetupError.NetworkNotFound
                    else -> SetupError.Wifi
                })
            }
            override fun deviceProvisioningSuccess() { done.complete(null) }
            override fun onProvisioningFailed(e: Exception?) { done.complete(SetupError.Wifi) }
        })
        // The board gives a network up to a minute before it says no.
        val outcome = withTimeoutOrNull(90_000) { listOf(done.await()) } ?: listOf(SetupError.Wifi)
        val failure = outcome.first() ?: return
        // So the board takes another try in the same session.
        val reset = CompletableDeferred<Unit>()
        runCatching {
            esp.resetWifiStatus(object : ResponseListener {
                override fun onSuccess(returnData: ByteArray?) { reset.complete(Unit) }
                override fun onFailure(e: Exception?) { reset.complete(Unit) }
            })
        }.onFailure { reset.complete(Unit) }
        withTimeoutOrNull(5_000) { reset.await() }
        throw failure
    }

    override suspend fun send(token: String) {
        val body = buildJsonObject { put("token", token) }.toString().toByteArray()
        // A lost answer is not a "no": the board stops Bluetooth as soon as
        // it has the token, so the caller waits for it to come online.
        val answer = send("lovearound-token", body, SetupError.Connection)
        // `{"ok":true}`, or `{"ok":false}` when the board could not keep it.
        if (said(answer)?.get("ok").asBool == false) throw SetupError.Token
    }

    override suspend fun sendPhoneLink() {
        val body = buildJsonObject { put("link", "phone") }.toString().toByteArray()
        val answer = send("lovearound-token", body, SetupError.Connection)
        if (said(answer)?.get("ok").asBool != true) throw SetupError.About
    }

    override fun close() {
        connected = null
        runCatching { EventBus.getDefault().unregister(this) }
        runCatching { device?.disconnectDevice() }
        device = null
    }

    private fun said(answer: ByteArray): JsonObject? =
        try { json.parseToJsonElement(String(answer, Charsets.UTF_8)).jsonObject } catch (e: Exception) { null }

    private suspend fun send(path: String, body: ByteArray, failing: SetupError): ByteArray {
        val esp = device ?: throw SetupError.Connection
        val done = CompletableDeferred<ByteArray?>()
        try {
            esp.sendDataToCustomEndPoint(path, body, object : ResponseListener {
                override fun onSuccess(returnData: ByteArray?) { done.complete(returnData ?: ByteArray(0)) }
                override fun onFailure(e: Exception?) { done.complete(null) }
            })
        } catch (e: Exception) {
            throw failing
        }
        return withTimeoutOrNull(30_000) { done.await() } ?: throw failing
    }
}

/**
 * A made-up board for the demo screens and «Посмотреть на примере»: a
 * tester without hardware walks the same screens. «12345678» is the
 * password that fits.
 */
class DemoBoardLink : BoardLink {
    companion object {
        const val NAME = "LoveAround-7C3A"
        const val PASSWORD = "12345678"
        val about: JsonObject = buildJsonObject {
            put("proto", 1); put("model", "heart-ring"); put("firmware", "2.1.0")
            put("wants", texts("receive", "send"))
            put("links", texts("server", "phone"))
            put("parts", JsonArray(listOf(
                buildJsonObject {
                    put("id", "ring"); put("kind", "light"); put("leds", 24)
                    put("settings", texts("on", "color", "brightness", "effect", "speed", "duration", "idle"))
                    put("effects", texts("glow", "heartbeat", "wave", "sparkle", "rainbow"))
                },
                buildJsonObject {
                    put("id", "beep"); put("kind", "sound")
                    put("settings", texts("on", "volume", "melody"))
                    put("melodies", texts("short", "two_notes", "heartbeat"))
                },
                buildJsonObject {
                    put("id", "btn"); put("kind", "button")
                    put("targets", texts("favorites"))
                    put("settings", texts("press", "long_press", "double_press", "confirm"))
                },
            )))
        }

        fun texts(vararg values: String) = JsonArray(values.map { JsonPrimitive(it) })
    }

    override suspend fun connect() { delay(700) }

    override suspend fun about(): JsonObject = about

    override suspend fun networks(): List<WifiNetwork> {
        delay(500)
        return listOf(WifiNetwork("Casa-Lisboa", -48, true), WifiNetwork("Casa-Lisboa-Guest", -61, false), WifiNetwork("MEO-4F2A", -74, true))
    }

    override suspend fun join(ssid: String, password: String) {
        delay(900)
        if (ssid != "Casa-Lisboa-Guest" && password != PASSWORD) throw SetupError.WrongPassword
    }

    override suspend fun send(token: String) { delay(400) }

    override suspend fun sendPhoneLink() { delay(400) }

    override fun close() {}
}
