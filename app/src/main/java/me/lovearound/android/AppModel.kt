package me.lovearound.android

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.text.Collator
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import kotlin.random.Random

/**
 * What the phone shows and does: the account, the book, the devices,
 * signals out and in. The logic is the iPhone app's (ios/Phone/AppModel.swift).
 */
class AppModel(
    private val context: Context,
    val demo: Demo?,
    /** The made-up account a tester without hardware walks («Посмотреть на примере»): a second model over the real one, which it never touches. */
    val isSample: Boolean = false,
    /** The request of «Кому-нибудь»; a test answers it itself. */
    private val signalAnyone: suspend (Api) -> Unit = { it.signalAnyone() },
) {
    enum class Tab { Hearts, Book, Toys, Settings }
    enum class PauseLength { Hour, UntilMorning, UntilResumed }
    enum class SettingsPage { Account, Who, Glow, Look, Does }

    /** A line over the tab bar for a moment: what failed, or «Скопировано». */
    data class Toast(val text: String, val failed: Boolean = false)

    /**
     * The «Подключить устройство» pages; with a device, it is set up again
     * over Bluetooth (a new Wi-Fi, a new place) and keeps its name and values.
     */
    data class Connecting(val again: Device? = null, /** A demo opens one of its screens. */ val demoStep: String? = null,
                          val id: Long = System.nanoTime()) {
        /**
         * The steps so far (ui/Connect.kt's ConnectFlow), kept here and not
         * by the page: Android makes the page anew when the phone is turned
         * or its theme changes, and a setup under way must not start over.
         */
        var flow: Any? = null
        /** Lets go of the Bluetooth link once the pages close. */
        var onClose: (() -> Unit)? = null
    }

    /**
     * «Отключить» of a Bluetooth-only toy went through: what is left to do
     * by hand. `heard`: the toy was near and forgot the account, keeping
     * the pairing; `unpaired`: it was away, and the phone's own pairing with
     * it is gone.
     */
    data class ToyGone(val name: String, val heard: Boolean, val unpaired: Boolean)

    /** A signal just went: the edges glow in the person's color, emoji float up. */
    data class Outgoing(val color: Color, val stars: Boolean, val seed: Int, val text: String, val id: Long = System.nanoTime())

    companion object {
        /** The circle for «Кому-нибудь на свете» in `justSent`. */
        const val ANYONE_ID = "anyone"
        /** «Рядом» holds 12 at most: the server refuses a 13th. */
        const val MAX_CLOSE = 12
        /** A paused-until-resumed phone: far enough. */
        val FOREVER: Instant = Instant.parse("9999-01-01T00:00:00Z")
        const val SEND_GLOW_MS = 4200L
        /**
         * The switch: true holds every email account whose address isn't
         * confirmed at «Проверь почту» without «Позже». Off, only the server's
         * 403 email_not_verified does; a new account sees the screen with «Позже».
         */
        const val APP_REQUIRES_VERIFY = false

        private val sentMap = MapSerializer(String.serializer(), Long.serializer())

        /** A widget or a quick setting sent one with the app not running: as if from here. */
        fun noteSent(context: Context, id: String) {
            val prefs = context.getSharedPreferences("app", Context.MODE_PRIVATE)
            val last = prefs.getString("lastSent", null)?.let {
                try { json.decodeFromString(sentMap, it) } catch (e: Exception) { null }
            } ?: emptyMap()
            prefs.edit().putString("lastSent", json.encodeToString(sentMap, last + (id to System.currentTimeMillis())))
                .putBoolean("starting", false).apply()
        }

        /** The code of an invite link (or the bare code), as typed; null if it can't be one. */
        /** The code of a Love ID link copied to the clipboard: only a link, not any word that looks like a code. */
        fun pastedInvite(text: String?): String? {
            if (text == null || !Regex("lovearound\\.me/(?:[a-z]{2}/)?i/|lovearound://add/").containsMatchIn(text)) return null
            return inviteId(text)
        }

        fun inviteId(input: String): String? {
            var text = input.trim()
            for (marker in listOf("/i/", "lovearound://add/", "needed://add/")) {
                val at = text.lastIndexOf(marker)
                if (at >= 0) text = text.substring(at + marker.length)
            }
            // The link ends at a space, a new line or a dot after it in a message.
            text = text.split(Regex("[/?#\\s]")).firstOrNull() ?: ""
            text = text.trim { !it.isLetterOrDigit() && it != '-' }.trim('-')
            // 10 characters of the server's alphabet, dashes anywhere. The server
            // never says whether a code is taken, so this is the only check a
            // typo gets: no 0, 1, I, L, O or U.
            val alphabet = "23456789ABCDEFGHJKMNPQRSTVWXYZ"
            val code = text.uppercase().filter { it != '-' }
            if (code.length != 10 || !code.all { it in alphabet }) return null
            return text
        }

        /** The six digits of lovearound.me/login/devices#482913 or lovearound://pair/482913. */
        fun pairCode(uri: Uri): String? {
            val candidate = if (uri.scheme == "https") {
                if (uri.path?.startsWith("/login/devices") != true) return null
                uri.fragment
            } else uri.lastPathSegment
            val code = candidate?.filter { it != ' ' } ?: return null
            return if (code.length == 6 && code.all { it in '0'..'9' }) code else null
        }
    }

    internal val prefs = context.getSharedPreferences(if (demo != null) "demo" else "app", Context.MODE_PRIVATE)
    val scope: CoroutineScope = MainScope()
    val auth = Auth(context)
    val api = Api(auth).also { api ->
        // On the thread of the call: the screen changes on the main one.
        api.onNotVerified = { scope.launch { requireVerify() } }
    }
    val stream = Stream(context, auth, scope)
    /** Bluetooth: the nearby search and the toys this phone talks for. */
    val toys: ToyCenter = if (demo != null) ToyCenter(context, demo = true) else ToyCenter.shared(context)

    var signedIn by mutableStateOf(false); private set
    var email by mutableStateOf<String?>(null); private set
    var provider by mutableStateOf<String?>(null); private set
    /** Signed in with an email and a password whose address isn't confirmed (as the last ID token says). */
    var unconfirmed by mutableStateOf(false); private set
    /**
     * «Проверь почту» is up: Needed once the server answered 403
     * email_not_verified (or, with APP_REQUIRES_VERIFY, for any email account
     * whose address isn't confirmed): nothing else goes on until the link is
     * pressed. Soft, with «Позже», right after making an account and from «Аккаунт».
     */
    var verify by mutableStateOf<Verify?>(null); private set
    enum class Verify { Soft, Needed }
    /** The account was made just now: the screen says the email went out. */
    var verifyMade by mutableStateOf(false); private set
    /** When the last email with the link went from here: one a minute at most. */
    var verifySentAt by mutableStateOf(prefs.getLong("verifySentAt", 0)); private set
    var inviteUrl by mutableStateOf<String?>(null); private set
    private var book by mutableStateOf<List<Contact>>(emptyList())
    /** The book; the widgets get a copy of it (WidgetData). */
    var contacts: List<Contact>
        get() = book
        private set(value) {
            val changed = book != value
            book = value
            if (demo == null && signedIn) WidgetData.save(context, WidgetData.from(value))
            if (changed) writeContactsToToys()
        }
    var loaded by mutableStateOf(false); private set
    private var deviceList by mutableStateOf<List<Device>>(emptyList())
    /** Set outside this file only by DeviceModel.kt. */
    var devices: List<Device>
        get() = deviceList
        internal set(value) {
            deviceList = value
            keepForNextStart()
            // A book changed: its toy's list follows (sent only if it differs).
            writeContactsToToys()
        }
    private val hiddenLost = HiddenLost(prefs)
    internal val nightLights = NightLights(prefs)
    /** Out of touch, and not put away by hand: what «Нет связи с …» on the home screen says. */
    val lostToShow: List<Device> get() = hiddenLost.shown(lostDevices(devices))
    /** The cross or a swipe on that banner: every device it named. */
    fun hideLost(lost: List<Device>) = hiddenLost.hide(lost)

    var devicesLoaded by mutableStateOf(false); private set
    var devicesProblem by mutableStateOf<String?>(null); private set
    /** This phone's own device in the list (PhoneDevice.kt), once it is made. */
    var ownDeviceId by mutableStateOf<String?>(null); private set

    var tab by mutableStateOf(Tab.Hearts)
    /** The add page, opened by «+» or a Love ID link: the link to fill in. */
    var adding by mutableStateOf<String?>(null)
    /** The pairing page, opened by a device's QR. */
    var pairing by mutableStateOf<String?>(null)
    private var connectingNow by mutableStateOf<Connecting?>(null)
    var connecting: Connecting?
        get() = connectingNow
        set(value) {
            val old = connectingNow
            connectingNow = value
            if (old !== value) old?.onClose?.invoke()
        }
    var toyGone by mutableStateOf<ToyGone?>(null)
    /** «Посмотреть на примере» is open: the made-up account, drawn over this one. */
    var sample by mutableStateOf<AppModel?>(null); private set
    /** «＋» among the circles: who of the book goes into «Рядом». */
    var choosingClose by mutableStateOf(false)
    /** The person whose card is open. */
    var editing by mutableStateOf<Contact?>(null)
    /** The pages open in «Настройки». */
    var settingsPath by mutableStateOf<List<SettingsPage>>(emptyList())
    /** The device cards open in «Устройства», by id, and a sub-page after a slash. */
    var toysPath by mutableStateOf<List<String>>(emptyList())

    /** A device's card, from a hint on the home screen. */
    fun openDevice(id: String) {
        tab = Tab.Toys
        toysPath = listOf(id)
    }

    var toast by mutableStateOf<Toast?>(null); private set
    var outgoing by mutableStateOf<Outgoing?>(null); private set
    var justSent by mutableStateOf<String?>(null); private set
    var signInProblem by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    /** Before Android asks about notifications: what they are for, once after signing in. */
    var notifyIntro by mutableStateOf(false); private set
    /** «Как это работает», once after the first sign-in on this phone. */
    var howItWorks by mutableStateOf(false); private set
    /** «С чего начать» on the home screen: from an empty book until the first heart. */
    var starting by mutableStateOf(prefs.getBoolean("starting", false)); private set
    var sharedLoveId by mutableStateOf(prefs.getBoolean("sharedLoveID", false)); private set
    /** The server has been out of reach for a few seconds: signals don't come. */
    var offline by mutableStateOf(false); private set

    var incoming by mutableStateOf(false); private set
    var signalSeed by mutableStateOf(0); private set

    /** The screen edges glow in it when a signal comes; stays on this phone. */
    var myColor by mutableStateOf(prefs.getInt("myColor", 1))
        private set
    var receiveHere by mutableStateOf(prefs.getBoolean("receiveHere", true)); private set
    var acceptAnyone by mutableStateOf(prefs.getBoolean("acceptAnyone", true)); private set
    /** The hour between signals to anyone. */
    val anyoneWait = if (demo != null) AnyoneWait(prefs) else AnyoneWait.of(context)
    /** One to anyone is on its way: no answer from the server yet. */
    var sendingAnyone by mutableStateOf(false); private set
    var pausedUntil by mutableStateOf(prefs.getLong("pausedUntil", 0).takeIf { it > 0 }?.let { Instant.ofEpochMilli(it) }); private set
    var quietHours by mutableStateOf(prefs.getString("quietHours", null)?.let {
        try { json.decodeFromString(QuietHours.serializer(), it) } catch (e: Exception) { null }
    }); private set
    var notifyLook by mutableStateOf(NotifyLook.current(context)); private set
    var notifyWords by mutableStateOf(NotifyLook.withWords(context)); private set
    var vibrates by mutableStateOf(NotifyLook.vibrates(context)); private set
    /** Android's notification permission, as last seen. */
    var notificationsAllowed by mutableStateOf(demo != null || Push.allowed(context)); private set
    /** Battery settings forbid the app to wake for a heart (Hints). */
    var backgroundRestricted by mutableStateOf(demo == null && Hints.backgroundRestricted(context)); private set
    /** No Google Play services on this phone: no push at all. */
    var noGoogle by mutableStateOf(demo == null && Hints.noGoogle(context)); private set
    /** Made-up screens only: Bluetooth off for the hint. */
    private var demoBluetoothOff by mutableStateOf(false)
    /** Toys this phone talks for can't be reached: Bluetooth is off. */
    val bluetoothOff: Boolean get() = demoBluetoothOff || toys.radio == ToyCenter.Radio.Off

    /** When each contact last got a signal from here: the book puts them first. */
    private var lastSent: Map<String, Long> = prefs.getString("lastSent", null)?.let {
        try { json.decodeFromString(MapSerializer(String.serializer(), Long.serializer()), it) } catch (e: Exception) { null }
    } ?: emptyMap()
        set(value) { field = value; prefs.edit().putString("lastSent", json.encodeToString(MapSerializer(String.serializer(), Long.serializer()), value)).apply() }

    private var pendingAdd: String? = null
    private var pendingPair: String? = null
    private var toastJob: Job? = null
    private var outgoingJob: Job? = null
    private var anyoneSend: Job? = null
    private var goingOffline: Job? = null
    private var saving: Job? = null
    private var reorderSave: Job? = null
    private var cacheSave: Job? = null
    private var pushSync: Job? = null
    /** One request about this phone's own device at a time. */
    private val phoneLock = Mutex()
    /** Counts writes to it: a list asked for before one is not mirrored. */
    private var phoneWrites = 0
    private var foreground = false
    // Device values on their way to the server (DeviceModel.kt), and the
    // wait before sending.
    internal val unsaved = UnsavedValues()
    internal val valueWaits = mutableMapOf<String, Job>()
    /** When a heart last went to the toys: the socket and the notification both come for one heart. */
    internal var lastToyHeart = 0L
    /** The contacts message each toy last got, so it is sent only on a change. */
    internal val toyContacts = mutableMapOf<String, String>()
    internal var demoRevision = 0

    /**
     * «Посмотреть на примере» is offered in builds for testers and debug
     * builds only (`SAMPLE` in app/build.gradle.kts), never on the demo
     * screens, where it would get into the screenshots.
     */
    val offersSample: Boolean get() = BuildConfig.SAMPLE && !isSample && demo == null

    fun openSample() {
        sample = AppModel(context, Demo("sample"), isSample = true)
    }

    fun closeSample() {
        sample?.connecting = null
        sample?.scope?.cancel()
        sample = null
    }

    init {
        if (demo != null) prefs.edit().clear().apply()
        stream.anyone = acceptAnyone
        stream.onSignal = { receive() }
        stream.onLimits = { seconds, openedAt -> anyoneWait.told(seconds, openedAt) }
        stream.onAuthLost = { signOut() }
        stream.onOnline = { connectionChanged(it) }
        stream.onSync = {
            scope.launch {
                // Not halfway through saving a new order: that would show it half-applied.
                saving?.join()
                reload()
            }
        }
        stream.onDevicesSync = { scope.launch { loadDevices() } }
        listenToToys()
        if (demo != null) {
            demo.apply(this)
        } else {
            WidgetData.setMyColor(context, myColor)
            auth.session?.let {
                signedIn = true
                email = it.email
                ownDeviceId = OwnDevice.idFor(prefs.getString("ownDevice", null), it.uid)
                // Not confirmed at the last look: the screen at once, no book behind it.
                if (prefs.getBoolean("verifyNeeded", false)) {
                    verify = Verify.Needed
                    unconfirmed = true
                }
                drawLastSeen()
                toys.start()
            }
        }
    }

    // In front and behind

    /** The app came to the front: no socket is kept behind, so connect again. */
    fun becameActive() {
        foreground = true
        if (demo != null || !signedIn) return
        // Back from the email: maybe confirmed already.
        if (verify != null) scope.launch { checkVerified(quiet = true) }
        if (verify == Verify.Needed) return
        // Over by itself: the server has no pause either, so nothing to send.
        pausedUntil?.let { if (!it.isAfter(Instant.now())) applyPaused(null) }
        if (receiveHere) stream.start()
        scope.launch { reload() }
        refreshPush()
        // Their values, whether they are online, and this phone's own
        // settings (changed from another app) change behind the app's back.
        scope.launch { loadDevices() }
        toys.start()
    }

    fun wentToBackground() {
        foreground = false
        if (demo != null) return
        stream.stop()
        goingOffline?.cancel()
        offline = false
    }

    val inFront: Boolean get() = foreground

    suspend fun reload() {
        if (demo != null || !signedIn) return
        try {
            inviteUrl = api.me().inviteUrl
            contacts = api.contacts()
            if (contacts.isEmpty() && !starting) markStarting(true)
            loaded = true
            keepForNextStart()
            provider = auth.provider
            unconfirmed = provider == "password" && !auth.verified
            // An account made before the check, opened in this version for the first time.
            if (unconfirmed && APP_REQUIRES_VERIFY) requireVerify()
        } catch (e: AuthError) {
            if (e.endsSession) signOut()
            else if (!loaded) show(tr("Нет связи с сервером. Попробуем ещё раз чуть позже."), failed = true)
        } catch (e: Exception) {
            // A 403 email_not_verified brings «Проверь почту» (api.onNotVerified): no other word.
            if (!loaded && !(e is ApiError && e.notVerified)) show(tr("Нет связи с сервером. Попробуем ещё раз чуть позже."), failed = true)
        }
    }

    private fun connectionChanged(up: Boolean) {
        goingOffline?.cancel()
        if (up) offline = false
        else goingOffline = scope.launch { delay(5000); offline = true }
    }

    // Signals out

    fun send(contact: Contact) {
        lastSent = lastSent + (contact.id to System.currentTimeMillis())
        if (starting) markStarting(false)
        sent(contact.id, Palette.color(contact.color), tr("{name} — улетело ♥", "name" to contact.label)) { it.signal(contact.id) }
    }

    /**
     * One random person who takes them, once an hour. The server spends the
     * hour on the try even with nobody online, so «улетело» is all the
     * sender ever learns, and only once the server took it: another device
     * may have spent the hour. Until then the circle shows it is on its way.
     */
    fun sendToAnyone(star: Color) {
        if (sendingAnyone || anyoneWait.minutes() != null) return
        buzz(30)
        val startedAt = SystemClock.elapsedRealtime()
        if (demo != null) { anyoneWent(star, startedAt); return }
        sendingAnyone = true
        anyoneSend = scope.launch {
            // What `limits` says meanwhile goes into anyoneWait by itself; a
            // failure leaves that as it is.
            try {
                signalAnyone(api)
                anyoneWent(star, startedAt)
            } catch (e: CancellationException) {
                // Signed out: no longer ours to show.
                throw e
            } catch (e: AuthError) {
                sendingAnyone = false
                if (e.endsSession) signOut() else failedToSend()
            } catch (e: Exception) {
                sendingAnyone = false
                if (e is ApiError && e.status == 429) {
                    anyoneWait.refused(e.retryAfter)
                    show(tr("Кому-нибудь на свете уже улетело в этот час."))
                } else failedToSend()
            }
        }
    }

    private fun anyoneWent(star: Color, startedAt: Long) {
        sendingAnyone = false
        anyoneWait.accepted(startedAt)
        justSent = ANYONE_ID
        glow(Outgoing(star, stars = true, seed = Random.nextInt(1000), text = tr("Кому-нибудь на свете — улетело ✨")))
    }

    private fun sent(id: String, color: Color, text: String, call: suspend (Api) -> Unit) {
        buzz(30)
        justSent = id
        glow(Outgoing(color, stars = false, seed = Random.nextInt(1000), text = text))
        if (demo != null) return
        scope.launch {
            try {
                call(api)
            } catch (e: AuthError) {
                justSent = null
                if (e.endsSession) signOut() else failedToSend()
            } catch (e: ApiError) {
                justSent = null
                if (e.status == 429) {
                    buzz(200)
                    show(e.message, failed = true)
                } else failedToSend()
            } catch (e: Exception) {
                justSent = null
                failedToSend()
            }
        }
    }

    private fun failedToSend() {
        buzz(200)
        show(tr("Не улетело, проверь интернет"), failed = true)
    }

    fun glow(out: Outgoing) {
        outgoing = out
        outgoingJob?.cancel()
        outgoingJob = scope.launch {
            delay(SEND_GLOW_MS)
            outgoing = null
            justSent = null
        }
    }

    fun show(text: String, failed: Boolean = false) {
        toast = Toast(text, failed)
        toastJob?.cancel()
        toastJob = scope.launch {
            delay(if (failed) 4000 else 2500)
            toast = null
        }
    }

    // Signals in

    /** From the stream, or a notification while the app is in front: the same heart. */
    fun receive() {
        heartForToys()
        // Not shown, and not kept for later: a signal is about the moment.
        if (!receiveHere || isPaused || isQuiet || incoming) return
        showSignal()
    }

    /** A heart's notification was tapped: the app opens glowing. */
    fun tapped() {
        if (!signedIn || incoming) return
        scope.launch { delay(400); showSignal() }
    }

    /** The glowing edges, the hearts, a buzz in the hand («Вибрация»). */
    fun showSignal() {
        signalSeed = Random.nextInt(1000)
        incoming = true
        if (vibrates) buzzPattern()
        val seed = signalSeed
        scope.launch {
            delay(5500)
            if (signalSeed == seed) incoming = false
        }
    }

    fun dismissSignal() { incoming = false }

    private fun buzz(ms: Long) {
        val vibrator = context.getSystemService(Vibrator::class.java) ?: return
        vibrator.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    private fun buzzPattern() {
        val vibrator = context.getSystemService(Vibrator::class.java) ?: return
        vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 60, 120, 60), -1))
    }

    // Pause

    val isPaused: Boolean get() = pausedUntil?.isAfter(Instant.now()) == true

    val pauseText: String
        get() {
            val until = pausedUntil ?: return ""
            if (!isPaused) return ""
            if (until == FOREVER) return tr("Пауза, пока не снимешь")
            val local = ZonedDateTime.ofInstant(until, ZoneId.systemDefault())
            val time = local.toLocalTime().format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(Strings.locale))
            return if (local.toLocalDate() == LocalDate.now()) tr("Пауза до {time}", "time" to time)
            else tr("Пауза до завтра, {time}", "time" to time)
        }

    fun pause(length: PauseLength) {
        setPaused(when (length) {
            PauseLength.Hour -> Instant.now().plusSeconds(3600)
            PauseLength.UntilMorning -> {
                val zone = ZoneId.systemDefault()
                val today8 = LocalDate.now().atTime(LocalTime.of(8, 0)).atZone(zone)
                (if (today8.toInstant().isAfter(Instant.now())) today8 else today8.plusDays(1)).toInstant()
            }
            PauseLength.UntilResumed -> FOREVER
        })
    }

    fun resume() = setPaused(null)

    private fun setPaused(at: Instant?) {
        // To the second, as the server keeps it: its copy then reads back the same.
        val until = at?.truncatedTo(ChronoUnit.SECONDS)
        val before = pausedUntil
        applyPaused(until)
        savePhone(DeviceChange(setsPause = true, pausedUntil = until)) { if (pausedUntil == until) applyPaused(before) }
    }

    private fun applyPaused(until: Instant?) {
        pausedUntil = until
        prefs.edit().putLong("pausedUntil", until?.toEpochMilli() ?: 0).apply()
    }

    val isQuiet: Boolean get() = quietHours?.contains() == true

    // Settings of this phone: the color and the look stay here; «Получать
    // сердечки», «от кого угодно», quiet hours and the pause are its device's.

    fun updateMyColor(index: Int) {
        myColor = index
        prefs.edit().putInt("myColor", index).apply()
        if (demo == null) WidgetData.setMyColor(context, index)
    }

    fun updateReceiveHere(on: Boolean) {
        val before = receiveHere
        applyReceive(on)
        savePhone(DeviceChange(capabilities = if (on) listOf("receive") else emptyList())) { if (receiveHere == on) applyReceive(before) }
    }

    fun updateAcceptAnyone(on: Boolean) {
        val before = acceptAnyone
        applyAnyone(on)
        savePhone(DeviceChange(acceptAnyone = on)) { if (acceptAnyone == on) applyAnyone(before) }
    }

    fun updateQuietHours(hours: QuietHours?) {
        val before = quietHours
        applyQuiet(hours)
        savePhone(DeviceChange(setsQuietHours = true, quietHours = hours)) { if (quietHours == hours) applyQuiet(before) }
    }

    private fun applyReceive(on: Boolean) {
        receiveHere = on
        prefs.edit().putBoolean("receiveHere", on).apply()
        if (demo != null || !signedIn) return
        if (on) {
            if (foreground) stream.start()
        } else {
            stream.stop()
            goingOffline?.cancel()
            offline = false
        }
    }

    private fun applyAnyone(on: Boolean) {
        acceptAnyone = on
        prefs.edit().putBoolean("acceptAnyone", on).apply()
        // The app's own socket keeps its local filter (spec B6).
        stream.anyone = on
        stream.restart()
    }

    private fun applyQuiet(hours: QuietHours?) {
        quietHours = hours
        prefs.edit().putString("quietHours", hours?.let { json.encodeToString(QuietHours.serializer(), it) }).apply()
    }

    /** The four as they are here now. */
    private val phoneSettings: PhoneSettings get() = PhoneSettings(receiveHere, acceptAnyone, quietHours, pausedUntil)

    /** What a refused save says: the 429's wait, or that it did not save. */
    internal fun saveError(e: Exception): String =
        if (e is ApiError && e.status == 429) e.message else tr("Не получилось сохранить")

    fun updateNotifyLook(look: NotifyLook) {
        notifyLook = look
        if (demo == null) NotifyLook.setCurrent(context, look)
    }

    fun updateNotifyWords(on: Boolean) {
        notifyWords = on
        if (demo == null) NotifyLook.setWithWords(context, on)
    }

    fun updateVibrates(on: Boolean) {
        vibrates = on
        if (demo == null) NotifyLook.setVibrates(context, on)
        if (on) buzzPattern()
    }

    /** A widget or a quick setting sent one to a person while the app is running. */
    fun sentElsewhere(id: String) {
        lastSent = lastSent + (id to System.currentTimeMillis())
        if (starting) markStarting(false)
    }

    private fun markStarting(on: Boolean) {
        starting = on
        prefs.edit().putBoolean("starting", on).apply()
    }

    // Notifications

    /** What Android allows, then the token; the intro screen comes first, once. */
    fun refreshPush() {
        if (demo != null || !signedIn) return
        notificationsAllowed = Push.allowed(context)
        backgroundRestricted = Hints.backgroundRestricted(context)
        noGoogle = Hints.noGoogle(context)
        if (!notificationsAllowed && receiveHere && !prefs.getBoolean("notifyIntroSeen", false) && !howItWorks) {
            notifyIntro = true
        }
        Push.token { syncPush() }
    }

    /** After Android's own question was answered. */
    fun notificationsAnswered() {
        notificationsAllowed = Push.allowed(context)
        syncPush()
    }

    fun closeNotifyIntro() {
        if (demo == null) prefs.edit().putBoolean("notifyIntroSeen", true).apply()
        notifyIntro = false
    }

    fun closeHowItWorks() {
        if (demo == null) prefs.edit().putBoolean("howItWorksSeen", true).apply()
        howItWorks = false
        refreshPush()
    }

    /** «Мой Love ID» of «С чего начать» opened the share sheet. */
    fun openedShare() {
        if (!sharedLoveId) {
            sharedLoveId = true
            prefs.edit().putBoolean("sharedLoveID", true).apply()
        }
    }

    /** «С чего начать» is on the home screen. */
    val showsStart: Boolean get() = loaded && (contacts.isEmpty() || starting)

    /**
     * Makes this phone's device once there is a push token, and tells the
     * device a new token. After a moment, so several calls make one.
     */
    fun syncPush() {
        if (demo != null || !signedIn) return
        if (Push.lastToken(context) == null) return
        pushSync?.cancel()
        pushSync = scope.launch {
            delay(600)
            // Not this job's own work: a request on its way must not be cancelled.
            scope.launch { phoneLock.withLock { ensurePhone() } }
        }
    }

    /**
     * Spec B1: `POST /v1/devices` (kind android) if none is remembered, then
     * its push address, then once the four settings as they are here. Each
     * step is remembered, so a failed one is tried again at the next launch
     * or token. Called holding `phoneLock`.
     */
    private suspend fun ensurePhone(again: Boolean = false) {
        if (demo != null || !signedIn) return
        val token = Push.lastToken(context) ?: return
        val uid = auth.session?.uid ?: return
        try {
            val id = ownDeviceId ?: run {
                val name = phoneName(runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull(), Build.MODEL ?: "")
                val made = api.addPhone(name)
                if (!signedIn || auth.session?.uid != uid) return
                rememberOwn(uid, made.id)
                if (devicesLoaded) replace(made)
                made.id
            }
            if (prefs.getString("ownDevicePush", null) != token) {
                api.putDevicePush(id, token)
                prefs.edit().putString("ownDevicePush", token).apply()
            }
            if (!prefs.getBoolean("ownDeviceSettled", false)) {
                phoneWrites++
                val updated = api.updateDevice(id, phoneSettings.change().body())
                prefs.edit().putBoolean("ownDeviceSettled", true).apply()
                if (devicesLoaded) replace(updated)
            }
        } catch (e: ApiError) {
            // Removed from another app: made again, with the settings as they are here.
            if (e.status == 404 && !again) {
                forgetOwn()
                ensurePhone(again = true)
            }
        } catch (e: AuthError) {
            if (e.endsSession) signOut()
        } catch (e: Exception) {
            // Tried again at the next launch or token.
        }
    }

    /**
     * One change of the four to this phone's device. Without a device yet it
     * waits here: making the device carries it over. Refused: the local value
     * goes back (`undo`) and the reason shows.
     */
    private fun savePhone(change: DeviceChange, undo: () -> Unit) {
        if (demo != null || !signedIn) return
        scope.launch {
            phoneLock.withLock {
                val id = ownDeviceId ?: return@withLock
                // The first PATCH never went: it carries this one too.
                if (!prefs.getBoolean("ownDeviceSettled", false)) return@withLock ensurePhone()
                phoneWrites++
                try {
                    val updated = api.updateDevice(id, change.body())
                    if (devicesLoaded) replace(updated)
                } catch (e: ApiError) {
                    if (e.status == 404) {
                        forgetOwn()
                        ensurePhone()
                    } else {
                        undo()
                        show(saveError(e), failed = true)
                    }
                } catch (e: AuthError) {
                    if (e.endsSession) signOut() else { undo(); show(saveError(e), failed = true) }
                } catch (e: Exception) {
                    undo()
                    show(saveError(e), failed = true)
                }
            }
        }
    }

    /** Spec B2: the device's own entry is right; another app may have changed it. */
    private fun mirror(device: Device) {
        val there = PhoneSettings.of(device, phoneSettings)
        if (there.receive != receiveHere) applyReceive(there.receive)
        if (there.anyone != acceptAnyone) applyAnyone(there.anyone)
        if (there.quietHours != quietHours) applyQuiet(there.quietHours)
        if (there.pausedUntil != pausedUntil?.takeIf { isPaused }) applyPaused(there.pausedUntil)
    }

    private fun rememberOwn(uid: String, id: String) {
        ownDeviceId = id
        prefs.edit().putString("ownDevice", OwnDevice.encode(uid, id))
            .remove("ownDevicePush").putBoolean("ownDeviceSettled", false)
            // The address the old PUT /v1/push was given: the server drops that phone itself.
            .remove("pushToken").apply()
    }

    private fun forgetOwn() {
        ownDeviceId = null
        prefs.edit().remove("ownDevice").remove("ownDevicePush").remove("ownDeviceSettled").apply()
    }

    // The book

    /** The circles, in the order set by hand. */
    val closeContacts: List<Contact> get() = contacts.filter { it.isClose }

    /** Everyone else, the most recently signalled first, then by name. */
    val otherContacts: List<Contact>
        get() {
            val collator = Collator.getInstance(Strings.locale)
            return contacts.filter { !it.isClose }.sortedWith { a, b ->
                val ta = lastSent[a.id] ?: 0
                val tb = lastSent[b.id] ?: 0
                if (ta != tb) tb.compareTo(ta) else collator.compare(a.label, b.label)
            }
        }

    /** The home screen's circles: the close ones, or, with nobody close yet, the first of the book. */
    val homeCircles: List<Contact>
        get() = closeContacts.ifEmpty { otherContacts.take(9) }

    val closeFull: Boolean get() = closeContacts.size >= MAX_CLOSE

    /** For a new contact, as the server picks: a color nobody in the book has yet. */
    fun freeColor(): Int {
        val used = contacts.mapNotNull { it.color }.toSet()
        val free = Palette.all.indices.filter { it !in used }
        return free.ifEmpty { Palette.all.indices.toList() }.random()
    }

    suspend fun addContact(code: String, label: String, color: Int, close: Boolean) {
        if (demo != null) {
            contacts = contacts + Contact(System.nanoTime().toString(), label, contacts.size, close, color, "https://lovearound.me/i/$code")
            return
        }
        val contact = api.addContact(code, label, close, color)
        contacts = contacts + contact.copy(color = contact.color ?: color)
    }

    suspend fun updateContact(contact: Contact, label: String, color: Int, close: Boolean) {
        val colorChanged = color != (contact.color ?: 0)
        if (demo == null && (label != contact.label || close != contact.isClose || colorChanged)) {
            api.updateContact(contact.id,
                label = label.takeIf { it != contact.label },
                close = close.takeIf { it != contact.isClose },
                color = color.takeIf { colorChanged })
        }
        contacts = contacts.map { if (it.id == contact.id) it.copy(label = label, close = close, color = color) else it }
    }

    suspend fun remove(contact: Contact) {
        if (demo == null) api.deleteContact(contact.id)
        contacts = contacts.filter { it.id != contact.id }
        lastSent = lastSent - contact.id
    }

    /** Into «Рядом» or out of it: shown at once, saved behind. */
    fun setClose(contact: Contact, close: Boolean) {
        if (close && closeFull) {
            show(tr("Рядом уже 12 человек: сначала убери кого-нибудь."), failed = true)
            return
        }
        contacts = contacts.map { if (it.id == contact.id) it.copy(close = close) else it }
        if (demo != null) return
        val previous = saving
        saving = scope.launch {
            previous?.join()
            try {
                api.updateContact(contact.id, close = close)
            } catch (e: Exception) {
                show(if ((e as? ApiError)?.tooManyClose == true) e.message else saveError(e), failed = true)
                reload()
            }
        }
    }

    /** «＋» among the circles. With nobody in the book: the add page at once. */
    fun addToClose() {
        if (contacts.isEmpty()) adding = "" else choosingClose = true
    }

    /** A drag among the circles in the book: `from` and `to` are places among the close ones. */
    fun moveClose(from: Int, to: Int) {
        val close = closeContacts.toMutableList()
        if (from !in close.indices || to !in close.indices || from == to) return
        close.add(to, close.removeAt(from))
        // The close ones keep their slots in the whole list, in the new order.
        val list = contacts.toMutableList()
        val slots = list.indices.filter { list[it].isClose }
        for ((slot, person) in slots.zip(close)) list[slot] = person
        contacts = list
        reorderSave?.cancel()
        reorderSave = scope.launch {
            // A moment after the last change, so several moves are one save.
            delay(700)
            savePositions()
        }
    }

    private fun savePositions() {
        val changed = contacts.indices.filter { contacts[it].position != it }
        contacts = contacts.mapIndexed { i, c -> if (c.position != i) c.copy(position = i) else c }
        val updates = changed.map { contacts[it].id to it }
        if (updates.isEmpty() || demo != null) return
        val previous = saving
        saving = scope.launch {
            previous?.join()
            try {
                for ((id, position) in updates) api.updateContact(id, position = position)
            } catch (e: Exception) {
                show(tr("Не получилось сохранить порядок"), failed = true)
                reload()
            }
        }
    }

    /** The person's own Love ID, which can't be added to their own book. */
    fun isOwn(code: String): Boolean {
        val own = inviteUrl?.let { inviteId(it) } ?: return false
        fun bare(s: String) = s.uppercase().filter { it != '-' }
        return bare(own) == bare(code)
    }

    val shareText: String
        get() = tr("Добавь меня по этой ссылке и нажимай сердечко, когда думаешь обо мне ♥") + "\n" + (inviteUrl ?: "")

    // Devices

    suspend fun loadDevices() {
        if (demo != null || !signedIn) return
        val own = ownDeviceId
        val writes = phoneWrites
        val mark = unsaved.mark()
        try {
            val list = unsaved.upToDate { api.devices() }?.map(unsaved::settled) ?: return
            devicesLoaded = true
            devices = list
            hiddenLost.loaded(list)
            nightLights.loaded(list)
            if (own != null && own == ownDeviceId) {
                val mine = list.firstOrNull { it.id == own }
                when {
                    // Removed from another app: it comes back, made again.
                    mine == null -> { forgetOwn(); syncPush() }
                    writes == phoneWrites && !phoneLock.isLocked && prefs.getBoolean("ownDeviceSettled", false) -> mirror(mine)
                }
            }
            // Set from another phone or the site: a toy near hears of it now, not at its next link.
            for (device in list) {
                if (device.throughPhone && device.id in toys.near && !device.isApplied) writeSettings(device)
            }
            devicesProblem = null
        } catch (e: AuthError) {
            if (unsaved.isOver(mark)) return
            if (e.endsSession) signOut() else devicesProblem = tr("Не получилось загрузить устройства")
        } catch (e: Exception) {
            if (!unsaved.isOver(mark)) devicesProblem = tr("Не получилось загрузить устройства")
        }
    }

    /** A board of one's own: its token comes back once, to paste into the firmware. */
    suspend fun addBoard(name: String, capabilities: List<String>): String {
        if (demo != null) {
            devices = devices + Device(System.nanoTime().toString(), "custom", name, capabilities)
            return "dev_demo_7Hq2kLx9WbN4sP0aZr"
        }
        val (device, token) = api.addDevice(name, capabilities)
        devices = devices + device
        return token
    }

    suspend fun removeDevice(device: Device) {
        if (demo == null) {
            try { api.deleteDevice(device.id) } catch (e: Exception) {
                show(tr("Не получилось отключить, попробуй ещё раз"), failed = true)
                return
            }
        }
        forgetDevice(device)
        valueWaits.remove(device.id)?.cancel()
        unsaved.forget(device.id)
        devices = devices.filter { it.id != device.id }
        toysPath = toysPath.filter { !it.startsWith(device.id) }
    }

    /** Saves a change to a device and shows it as the server now has it; false if it didn't take. */
    suspend fun changeDevice(id: String, change: DeviceChange): Boolean {
        val before = devices.firstOrNull { it.id == id } ?: return false
        devices = devices.map { if (it.id == id) change.applied(it) else it }
        if (demo != null) return true
        if (id == ownDeviceId) phoneWrites++
        val mark = unsaved.mark()
        return try {
            val answer = api.updateDevice(id, change.body())
            if (unsaved.isOver(mark)) return false
            if (unsaved.isStale(id, mark)) {
                // Its settings may be from before a save that came meanwhile, or the device is gone: the list knows.
                scope.launch { loadDevices() }
                return true
            }
            unsaved.edited(id)
            val updated = unsaved.settled(answer)
            devices = devices.map { if (it.id == id) updated else it }
            // This phone's own card: its switches here follow.
            if (id == ownDeviceId) mirror(updated)
            // A toy hears of its new name or of what it may do from this phone.
            if (updated.throughPhone) writeSettings(updated)
            true
        } catch (e: AuthError) {
            if (e.endsSession && !unsaved.isOver(mark)) signOut()
            false
        } catch (e: Exception) {
            if (unsaved.isOver(mark)) return false
            // Its settings are not this change's: they stay as they are now.
            devices = devices.map { if (it.id == id) before.valuesOf(it) else it }
            show(saveError(e), failed = true)
            false
        }
    }

    suspend fun newDeviceToken(device: Device): String =
        if (demo != null) "dev_demo_7Hq2kLx9WbN4sP0aZr4mT8vW3cJ6yQ1n" else api.newDeviceToken(device.id)

    suspend fun findPairing(code: String): PairingCard =
        if (demo != null) PairingCard("Galaxy Watch", "watch", listOf("receive", "send")) else api.findPairing(code)

    suspend fun confirmPairing(code: String) {
        if (demo == null) api.confirmPairing(code)
        loadDevices()
    }

    // Links

    fun handle(uri: Uri) {
        if (uri.scheme == "https" && uri.host == "lovearound.me") {
            val code = pairCode(uri)
            if (code != null) openPairing(code)
            else if (uri.path?.contains("/i/") == true) inviteId(uri.toString())?.let { openAdding(it) }
            return
        }
        if (uri.scheme != Config.URL_SCHEME) return
        when (uri.host) {
            "pair" -> pairCode(uri)?.let { openPairing(it) }
            "add" -> inviteId(uri.toString())?.let { openAdding(it) }
            "signin" -> finishSiteSignIn(uri)
        }
    }

    private fun openAdding(invite: String) {
        if (!signedIn) { pendingAdd = invite; return }
        // One's own Love ID, opened from a chat it was sent to: say what it is instead.
        if (isOwn(invite)) {
            show(tr("Это твоя ссылка: по ней тебя добавляют другие."))
            return
        }
        tab = Tab.Book
        pairing = null
        adding = invite
    }

    /**
     * The first launch, installed from someone's Love ID page: the page copied
     * the link on the way to Google Play, so the app offers to add them, as the
     * desktop apps do. Once, and only on a phone with no account here yet. The
     * clipboard can be read only while the window has focus (Android 10+).
     */
    fun offerPastedInviteOnFirstLaunch(context: Context) {
        if (demo != null || prefs.getBoolean("launchedBefore", false)) return
        prefs.edit().putBoolean("launchedBefore", true).apply()
        if (signedIn || pendingAdd != null || adding != null) return
        val clip = context.getSystemService(ClipboardManager::class.java) ?: return
        if (clip.primaryClipDescription?.hasMimeType("text/*") != true) return
        val text = clip.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        pastedInvite(text)?.let { openAdding(it) }
    }

    private fun openPairing(code: String) {
        if (!signedIn) { pendingPair = code; return }
        tab = Tab.Toys
        adding = null
        pairing = code
    }

    // Account

    /** «Войти через Google»: Google's account chooser over the app. */
    suspend fun signInWithGoogle(idToken: String) {
        signInProblem = null
        busy = true
        try {
            auth.signInWithGoogle(idToken)
            didSignIn()
        } catch (e: AuthError) {
            signInProblem = e.message
        } catch (e: Exception) {
            signInProblem = tr("Не получилось войти. Попробуй ещё раз.")
        } finally {
            busy = false
        }
    }

    /** «Войти по почте»: signs in, or makes the account. What went wrong, or null once in. */
    suspend fun signInWithEmail(email: String, password: String): String? {
        busy = true
        return try {
            val made = auth.signInWithEmail(email, password)
            // The link to confirm the address; not sent (offline, too many
            // tries): «Отправить ещё раз» is on the screen that follows.
            if (made) sendVerification()
            didSignIn(made)
            null
        } catch (e: Exception) {
            e.message ?: tr("Не получилось войти. Попробуй ещё раз.")
        } finally {
            busy = false
        }
    }

    // Confirming the address (an account made with an email and a password)

    /** The email with the link; what went wrong, or null. */
    suspend fun sendVerification(): String? {
        verifySentAt = System.currentTimeMillis()
        prefs.edit().putLong("verifySentAt", verifySentAt).apply()
        if (demo != null) return null
        return try {
            auth.sendVerification()
            null
        } catch (e: Exception) {
            e.message ?: tr("Не получилось, попробуй ещё раз")
        }
    }

    /**
     * An email account whose address isn't confirmed (or the server refused it
     * so): «Проверь почту» without «Позже», the socket at rest, until the link.
     */
    private fun requireVerify() {
        if (!signedIn || verify == Verify.Needed) return
        stream.stop()
        verify = Verify.Needed
        unconfirmed = true
        if (demo == null) prefs.edit().putBoolean("verifyNeeded", true).apply()
        // An account made before there were emails, or one sent long ago: one goes now.
        if (System.currentTimeMillis() - verifySentAt > 3_600_000) scope.launch { sendVerification() }
    }

    /** «Подтвердить» in «Аккаунт». */
    fun openVerify() { verify = Verify.Soft }

    /** «Позже»: on to the app, only while the server doesn't ask for it. */
    fun laterVerify() {
        if (verify != Verify.Soft) return
        verify = null
        verifyMade = false
        openPending()
    }

    /** An add or a pairing that waited for sign-in (and for «Проверь почту»). */
    private fun openPending() {
        pendingAdd?.let { pendingAdd = null; openAdding(it); return }
        pendingPair?.let { pendingPair = null; openPairing(it) }
    }

    /**
     * «Я подтвердил(а)», or back in the app: reloads the account and takes a
     * fresh token. What to tell the person, or null (confirmed, or `quiet`).
     */
    suspend fun checkVerified(quiet: Boolean = false): String? {
        if (verify == null) return null
        val done = try {
            if (demo != null) false else auth.checkVerified()
        } catch (e: Exception) {
            return if (quiet) null else e.message ?: tr("Не получилось, попробуй ещё раз")
        }
        if (!done) return if (quiet) null else tr("Пока не видим подтверждения. Нажми ссылку в письме и попробуй ещё раз.")
        val was = verify
        verify = null
        verifyMade = false
        unconfirmed = false
        prefs.edit().remove("verifyNeeded").apply()
        if (was == Verify.Needed && signedIn) {
            if (receiveHere && foreground) stream.start()
            scope.launch { reload() }
            refreshPush()
        }
        if (signedIn) openPending()
        return null
    }

    /** «Забыли пароль?»: what to tell the person. */
    suspend fun sendPasswordReset(email: String): String = try {
        auth.sendPasswordReset(email)
        tr("Письмо для нового пароля отправлено")
    } catch (e: Exception) {
        e.message ?: tr("Не получилось")
    }

    /** «Войти через Apple»: the site's sign-in page in a browser tab. */
    fun siteSignInUri(): Uri = SiteSignIn.start(context)

    private fun finishSiteSignIn(uri: Uri) {
        val opened = SiteSignIn.finish(context, uri)
        if (opened == null) {
            signInProblem = tr("Не получилось войти. Попробуй ещё раз.")
            return
        }
        try {
            auth.adopt(opened.uid, opened.email, opened.refreshToken)
            didSignIn()
        } catch (e: Exception) {
            signInProblem = tr("Не получилось войти. Попробуй ещё раз.")
        }
    }

    /** Debug builds: a test account's ID token, for an hour. */
    fun borrow(token: String) {
        auth.borrow(token)
        didSignIn()
    }

    private fun didSignIn(made: Boolean = false) {
        signInProblem = null
        signedIn = true
        email = auth.session?.email
        ownDeviceId = OwnDevice.idFor(prefs.getString("ownDevice", null), auth.session?.uid)
        provider = auth.provider
        unconfirmed = provider == "password" && !auth.verified
        tab = Tab.Hearts
        if (!prefs.getBoolean("howItWorksSeen", false)) howItWorks = true
        if (unconfirmed && APP_REQUIRES_VERIFY) {
            // The address first; the book, the socket and an add or a
            // pairing waiting here come after the link (checkVerified).
            verifyMade = made
            requireVerify()
            return
        }
        if (receiveHere && foreground) stream.start()
        scope.launch { reload() }
        refreshPush()
        if (unconfirmed && made) {
            // Just made: the email went; the screen says so, with «Позже»,
            // and an add or a pairing waiting here comes after it.
            verifyMade = true
            verify = Verify.Soft
            return
        }
        openPending()
    }

    /** «Выйти»: this phone's device goes first, while it still can say so (spec B5). */
    suspend fun signOutHere() {
        if (demo == null) {
            pushSync?.cancel()
            ownDeviceId?.let { id -> runCatching { api.deleteDevice(id) } }
            forgetOwn()
        }
        signOut()
    }

    /** Also when the session is lost: the phone itself stops taking notifications. */
    fun signOut() {
        stream.stop()
        pushSync?.cancel()
        // Kept for this account (a lost session signs in again); `signOutHere` forgets it.
        ownDeviceId = null
        cacheSave?.cancel()
        if (demo == null) {
            Push.forget(context)
            cacheFile.delete()
            auth.signOut()
            WidgetData.clear(context)
        }
        goingOffline?.cancel()
        offline = false
        signedIn = false
        email = null
        provider = null
        unconfirmed = false
        verify = null
        verifyMade = false
        if (demo == null) prefs.edit().remove("verifyNeeded").apply()
        inviteUrl = null
        contacts = emptyList()
        loaded = false
        devices = emptyList()
        devicesLoaded = false
        toysPath = emptyList()
        adding = null
        pairing = null
        connecting = null
        toyGone = null
        closeSample()
        unsaved.clear()
        valueWaits.values.forEach { it.cancel() }
        valueWaits.clear()
        toyContacts.clear()
        if (demo == null) toys.reset()
        editing = null
        choosingClose = false
        outgoing = null
        incoming = false
        notifyIntro = false
        howItWorks = false
        markStarting(false)
        sharedLoveId = false
        prefs.edit().putBoolean("sharedLoveID", false).apply()
        settingsPath = emptyList()
        tab = Tab.Hearts
        // Not carried over to whoever signs in here next.
        lastSent = emptyMap()
        applyPaused(null)
        hiddenLost.clear()
        nightLights.clear()
        anyoneSend?.cancel()
        sendingAnyone = false
        anyoneWait.clear()
    }

    suspend fun deleteAccount() {
        if (demo == null) {
            api.deleteMe()
            forgetOwn()
        }
        signOut()
    }

    val version: String get() = BuildConfig.VERSION_NAME

    // What was there last time

    /**
     * The book, the devices and the Love ID as the server last gave them:
     * drawn at once on the next start, then replaced by the server's.
     */
    @Serializable
    private data class LastSeen(val invite: String? = null, val contacts: List<Contact>, val devices: List<Device>? = null)

    private val cacheFile: File get() = File(context.filesDir, "last-seen.json")

    private fun drawLastSeen() {
        val last = try { json.decodeFromString(LastSeen.serializer(), cacheFile.readText()) } catch (e: Exception) { return }
        inviteUrl = last.invite
        contacts = last.contacts
        loaded = true
        last.devices?.let { devicesLoaded = true; devices = it }
    }

    internal fun keepForNextStart() {
        if (demo != null || !signedIn || !loaded) return
        cacheSave?.cancel()
        val last = LastSeen(inviteUrl, contacts, if (devicesLoaded) devices else null)
        cacheSave = scope.launch {
            delay(500)
            runCatching { cacheFile.writeText(json.encodeToString(LastSeen.serializer(), last)) }
        }
    }

    // Demo

    fun demoSet(
        signedIn: Boolean, contacts: List<Contact>, devices: List<Device> = emptyList(), tab: Tab = Tab.Hearts,
        pausedUntil: Instant? = null, receiveHere: Boolean = true,
        quietHours: QuietHours? = null, starting: Boolean = false, sharedLoveId: Boolean = false,
        notificationsAllowed: Boolean = true, backgroundRestricted: Boolean = false, noGoogle: Boolean = false,
        bluetoothOff: Boolean = false,
    ) {
        this.signedIn = signedIn
        email = if (signedIn) "anna@example.com" else null
        provider = if (signedIn) "google.com" else null
        inviteUrl = if (signedIn) "https://lovearound.me/i/GSSV7-A33HN" else null
        this.contacts = contacts
        loaded = signedIn
        this.devices = devices
        devicesLoaded = signedIn
        ownDeviceId = Demo.OWN_PHONE.takeIf { id -> devices.any { it.id == id } }
        toys.demoNear(devices.filter { it.throughPhone }.map { it.id })
        this.tab = tab
        anyoneWait.clear()
        this.receiveHere = receiveHere
        this.pausedUntil = pausedUntil
        this.quietHours = quietHours
        this.starting = starting || (signedIn && contacts.isEmpty())
        this.sharedLoveId = sharedLoveId
        this.notificationsAllowed = notificationsAllowed
        this.backgroundRestricted = backgroundRestricted
        this.noGoogle = noGoogle
        demoBluetoothOff = bluetoothOff
    }

    fun demoShowNotifyIntro() { notifyIntro = true }
    /** `made`: the account was made just now (with «Позже»); otherwise the server asked for it. */
    fun demoShowVerify(made: Boolean) {
        provider = "password"
        unconfirmed = true
        verifySentAt = System.currentTimeMillis() - 20_000
        verifyMade = made
        verify = if (made) Verify.Soft else Verify.Needed
    }
    fun demoUnconfirmed() { provider = "password"; unconfirmed = true }
    fun demoShowHowItWorks() { howItWorks = true }
}

/** What changes on a device; null fields stay as they are. */
data class DeviceChange(
    val name: String? = null,
    val capabilities: List<String>? = null,
    val acceptAnyone: Boolean? = null,
    /** Set: `quietHours` (null turns them off). */
    val setsQuietHours: Boolean = false,
    val quietHours: QuietHours? = null,
    val book: DeviceBook? = null,
    /** Set: `pausedUntil` (null ends the pause); a phone's only. */
    val setsPause: Boolean = false,
    val pausedUntil: Instant? = null,
) {
    fun body(): JsonObject = buildJsonObject {
        book?.let { put("book", it.toJson()) }
        name?.let { put("name", it) }
        capabilities?.let { put("capabilities", kotlinx.serialization.json.JsonArray(it.map { c -> JsonPrimitive(c) })) }
        acceptAnyone?.let { put("accept_anyone", it) }
        if (setsQuietHours) put("quiet_hours", quietHours?.let { json.encodeToJsonElement(QuietHours.serializer(), it) } ?: JsonNull)
        if (setsPause) put("paused_until", pausedUntil?.let { JsonPrimitive(it.toString()) } ?: JsonNull)
    }

    fun applied(device: Device): Device = device.copy(
        name = name ?: device.name,
        capabilities = capabilities ?: device.capabilities,
        acceptAnyone = acceptAnyone ?: device.acceptAnyone,
        quietHours = if (setsQuietHours) quietHours else device.quietHours,
        book = book ?: device.book,
        pausedUntil = if (setsPause) pausedUntil?.toString() else device.pausedUntil,
    )
}
