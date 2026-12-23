package me.lovearound.android.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.NetworkWifi1Bar
import androidx.compose.material.icons.filled.NetworkWifi2Bar
import androidx.compose.material.icons.filled.NetworkWifi3Bar
import androidx.compose.material.icons.filled.Pin
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SignalWifi4Bar
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.TheaterComedy
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import me.lovearound.android.ApiError
import me.lovearound.android.AppModel
import me.lovearound.android.BoardLink
import me.lovearound.android.Config
import me.lovearound.android.Demo
import me.lovearound.android.Hints
import me.lovearound.android.DemoBoardLink
import me.lovearound.android.Device
import me.lovearound.android.DeviceAbout
import me.lovearound.android.DevicePart
import me.lovearound.android.EspBoardLink
import me.lovearound.android.PartKind
import me.lovearound.android.SetupError
import me.lovearound.android.ToyCenter
import me.lovearound.android.WifiNetwork
import me.lovearound.android.dropUnfinished
import me.lovearound.android.known
import me.lovearound.android.makeBoard
import me.lovearound.android.makeToy
import me.lovearound.android.preview
import me.lovearound.android.rememberWifi
import me.lovearound.android.shownParts
import me.lovearound.android.title
import me.lovearound.android.tr
import me.lovearound.android.waitOnline

/** The steps of «Подключить устройство». */
enum class ConnectStep { Code, Board, Nearby, ToyNotice, Confirm, Wifi, Progress }

/**
 * A setup over Bluetooth, step by step (server docs, "Setup over
 * Bluetooth"): a board's `about` → the confirm screen → Wi-Fi → only then
 * the device on the server and its token → its first connection. A toy
 * without Wi-Fi: the note about this phone → pairing and its `about` → the
 * confirm screen → the device on the server, no token. A board that can do
 * both (`about.links`) asks which on the confirm screen; through the phone,
 * it is told so, restarts as a toy and is paired as one. The iPhone app's
 * ConnectFlow.
 */
class ConnectFlow(private val model: AppModel, private val context: Context, /** Set up again: the same device, a new token. */ val again: Device?) {
    enum class Mark { Waiting, Doing, Done }

    var path by mutableStateOf(listOf<ConnectStep>())
    /** The row being connected to. */
    var connectingTo by mutableStateOf<String?>(null)
    var problem by mutableStateOf<String?>(null)
    var picked by mutableStateOf<ToyCenter.Found?>(null)
    var about by mutableStateOf<DeviceAbout?>(null)
    var name by mutableStateOf(again?.name ?: "")
    var networks by mutableStateOf(listOf<WifiNetwork>())
    var lookingForNetworks by mutableStateOf(false)
    var ssid by mutableStateOf("")
    var otherNetwork by mutableStateOf(false)
    var password by mutableStateOf("")
    var wifiProblem by mutableStateOf<String?>(null)
    var marks by mutableStateOf(listOf(Mark.Waiting, Mark.Waiting, Mark.Waiting))
    var failed by mutableStateOf<String?>(null)
    var made by mutableStateOf<Device?>(null)
    var pairing by mutableStateOf(false)
    /** A board that can do both: through this phone rather than its own Wi-Fi. */
    var throughPhone by mutableStateOf(false)
    /** The phone holds a pairing the toy forgot and Android kept it: the way to its Bluetooth settings goes with the problem. */
    var stalePairing by mutableStateOf(false)

    private var raw = JsonObject(emptyMap())
    private var link: BoardLink? = null
    private var running = false
    /** The toy a switched board became, once found. */
    private var switchedToy: String? = null

    val isToy: Boolean get() = picked?.toy == true
    /** Ends up a toy this phone talks for: one already, or a board switched. */
    val asToy: Boolean get() = isToy || throughPhone
    /** The board said it can go either way. */
    val offersChoice: Boolean
        get() {
            val links = about?.links ?: return false
            return !isToy && "server" in links && "phone" in links
        }
    val finished: Boolean get() = marks.all { it == Mark.Done }
    /** The last step is on its way: no leaving until it ends one way or the other. */
    val busy: Boolean get() = path.lastOrNull() == ConnectStep.Progress && !finished && failed == null

    /** A row of the search was tapped. */
    fun pick(found: ToyCenter.Found) {
        if (connectingTo != null) return
        problem = null
        picked = found
        if (found.toy) {
            path = path + ConnectStep.ToyNotice
            return
        }
        connectingTo = found.id
        model.scope.launch {
            var opened: BoardLink? = null
            try {
                val link = if (model.demo != null) DemoBoardLink()
                else model.toys.board(found.id)?.let { (device, service) -> EspBoardLink(context, device, service) } ?: throw SetupError.NotFound
                opened = link
                link.connect()
                take(link.about(), found.name)
                this@ConnectFlow.link?.close()
                this@ConnectFlow.link = link
                model.toys.stopSearch()
                path = path + ConnectStep.Confirm
            } catch (e: Exception) {
                opened?.close()
                problem = message(e)
            }
            connectingTo = null
        }
    }

    /** «Понятно, дальше»: Android asks to pair, the toy says what it is. */
    fun pairToy() {
        val picked = picked ?: return
        if (pairing) return
        pairing = true
        problem = null
        stalePairing = false
        model.scope.launch {
            try {
                take(model.toys.pair(picked.id), picked.name)
                model.toys.stopSearch()
                path = path + ConnectStep.Confirm
            } catch (e: Exception) {
                problem = message(e)
                stalePairing = e is SetupError.StalePairing
            }
            pairing = false
        }
    }

    private fun take(about: JsonObject, fallback: String) {
        raw = about
        this.about = DeviceAbout.from(about)
        if (again == null && name.isEmpty()) name = this.about?.model ?: fallback
    }

    fun lookForNetworks() {
        val link = link ?: return
        if (lookingForNetworks) return
        lookingForNetworks = true
        model.scope.launch {
            networks = runCatching { link.networks() }.getOrDefault(emptyList())
            if (ssid.isEmpty()) networks.firstOrNull()?.let { ssid = it.ssid }
            if (networks.isEmpty()) otherNetwork = true
            lookingForNetworks = false
        }
    }

    val chosenSecured: Boolean get() = otherNetwork || networks.firstOrNull { it.ssid == ssid }?.secured ?: true

    /**
     * Wi-Fi first; the device on the server and its token only once the
     * board has joined; then Bluetooth is let go and the board's first
     * connection awaited. Whatever fails before that leaves no device.
     */
    fun connectBoard() {
        val link = link ?: return
        if (running) return
        running = true
        failed = null
        wifiProblem = null
        marks = listOf(Mark.Doing, Mark.Waiting, Mark.Waiting)
        path = path + ConnectStep.Progress
        val ssid = ssid.trim()
        model.scope.launch {
            try {
                link.join(ssid, if (chosenSecured) password else "")
            } catch (e: Exception) {
                // Back to Wi-Fi: nothing was made yet.
                wifiProblem = (e as? SetupError)?.message ?: SetupError.Wifi.message
                if (path.lastOrNull() == ConnectStep.Progress) path = path.dropLast(1)
                running = false
                return@launch
            }
            marks = listOf(Mark.Done, Mark.Doing, Mark.Waiting)
            var device: Device? = null
            try {
                val token: String
                if (again != null) {
                    token = model.newDeviceToken(again)
                    device = again
                } else {
                    val made = model.makeBoard(trimmedName, raw)
                    device = made.first
                    token = made.second
                }
                // The board drops Bluetooth once it has the token, and its
                // answer can be lost with the link: then only its coming
                // online tells whether it got it.
                var heard = true
                try {
                    link.send(token)
                } catch (e: SetupError.Connection) {
                    heard = false
                } catch (e: Exception) {
                    throw SetupError.Token
                }
                model.rememberWifi(device.id, ssid)
                marks = listOf(Mark.Done, Mark.Done, Mark.Doing)
                // Bluetooth is freed before the board's first TLS connection.
                link.close()
                this@ConnectFlow.link = null
                if (!model.waitOnline(device.id)) throw if (heard) SetupError.NeverOnline else SetupError.Token
                marks = listOf(Mark.Done, Mark.Done, Mark.Done)
                made = model.devices.firstOrNull { it.id == device.id } ?: device
            } catch (e: Exception) {
                link.close()
                this@ConnectFlow.link = null
                if (again == null) device?.let { model.dropUnfinished(it.id) }
                failed = message(e)
            }
            running = false
        }
    }

    /**
     * Through this phone: the board is told so over its setup link, comes
     * back a few seconds later as a Bluetooth toy (its own address, the
     * same name), and is paired and added like any toy. Set up again, the
     * old device goes once the new one is in.
     */
    fun connectThroughPhone() {
        val link = link ?: return
        val picked = picked ?: return
        if (running) return
        running = true
        failed = null
        stalePairing = false
        marks = listOf(Mark.Doing, Mark.Waiting, Mark.Waiting)
        path = path + ConnectStep.Progress
        model.scope.launch {
            try {
                link.sendPhoneLink()
                link.close()
                this@ConnectFlow.link = null
                val toy = findSwitched(picked.name)
                switchedToy = toy
                val said = model.toys.pair(toy)
                if (model.demo == null) take(said, picked.name)
                model.toys.stopSearch()
                marks = listOf(Mark.Done, Mark.Doing, Mark.Waiting)
                val device = model.makeToy(trimmedName, raw, toy)
                again?.let { model.removeDevice(it) }
                marks = listOf(Mark.Done, Mark.Done, Mark.Done)
                made = device
            } catch (e: Exception) {
                link.close()
                this@ConnectFlow.link = null
                failed = message(e)
                stalePairing = e is SetupError.StalePairing
            }
            running = false
        }
    }

    /** The board again, now advertising the toy service under its name. */
    private suspend fun findSwitched(name: String): String {
        if (model.demo != null) {
            delay(1200)
            return ToyCenter.DEMO_TOY
        }
        model.toys.search()
        repeat(100) {
            model.toys.found.firstOrNull { it.toy && it.name == name }?.let { return it.id }
            delay(300)
        }
        model.toys.stopSearch()
        throw SetupError.NotFound
    }

    fun connectToy() {
        val picked = picked ?: return
        if (running) return
        running = true
        failed = null
        marks = listOf(Mark.Done, Mark.Doing, Mark.Waiting)
        path = path + ConnectStep.Progress
        model.scope.launch {
            try {
                val device = model.makeToy(trimmedName, raw, picked.id)
                marks = listOf(Mark.Done, Mark.Done, Mark.Done)
                made = device
            } catch (e: Exception) {
                failed = message(e)
            }
            running = false
        }
    }

    private val trimmedName: String get() = name.trim().take(64).ifEmpty { tr("Устройство") }

    private fun message(e: Throwable): String {
        if (e is ApiError.Status && e.code == 409 && e.reason == "too_many_devices") return tr("Устройств уже много, отключи лишние")
        return (e as? SetupError)?.message ?: (e as? ApiError)?.message ?: tr("Не получилось, попробуй ещё раз")
    }

    /** From the start: the search again. */
    fun startOver() {
        link?.close()
        link = null
        failed = null
        problem = null
        stalePairing = false
        switchedToy?.let { if (made == null) model.toys.drop(it) }
        switchedToy = null
        throughPhone = false
        picked = null
        about = null
        password = ""
        marks = listOf(Mark.Waiting, Mark.Waiting, Mark.Waiting)
        path = if (again == null) listOf(ConnectStep.Nearby) else emptyList()
    }

    /** The page closed, finished or not. */
    fun leave() {
        link?.close()
        link = null
        model.toys.stopSearch()
        if (made == null) {
            picked?.let { if (it.toy) model.toys.drop(it.id) }
            switchedToy?.let { model.toys.drop(it) }
        }
    }

    /** A demo's screenshot of one step. */
    fun demo(step: String) {
        val board = ToyCenter.Found(ToyCenter.DEMO_BOARD, DemoBoardLink.NAME, -48, toy = false)
        val toy = ToyCenter.Found(ToyCenter.DEMO_TOY, Demo.said("Браслет «Пульс»", "Pulse band"), -66, toy = true)
        when (step) {
            "nearby" -> path = listOf(ConnectStep.Nearby)
            "confirmBoard", "wifi", "connected" -> {
                picked = board
                link = DemoBoardLink()
                take(DemoBoardLink.about, board.name)
                name = Demo.ring().name
                path = listOf(ConnectStep.Nearby, ConnectStep.Confirm)
                if (step != "confirmBoard") {
                    path = path + ConnectStep.Wifi
                    password = DemoBoardLink.PASSWORD
                }
                if (step == "connected") {
                    ssid = "Casa-Lisboa"
                    path = path + ConnectStep.Progress
                    marks = listOf(Mark.Done, Mark.Done, Mark.Done)
                    made = model.devices.firstOrNull { it.id == Demo.ring().id }
                }
            }
            "toyNotice" -> {
                picked = toy
                path = listOf(ConnectStep.Nearby, ConnectStep.ToyNotice)
            }
        }
    }
}

/** «Подключить устройство»: three ways in, the nearest first; a page over the tabs. */
@Composable
fun ConnectScreen(model: AppModel, connecting: AppModel.Connecting) {
    val context = LocalContext.current.applicationContext
    // Kept by the model, so a turn of the phone goes on where it was.
    val flow = remember(connecting.id) {
        connecting.flow as? ConnectFlow ?: ConnectFlow(model, context, connecting.again).also { flow ->
            connecting.demoStep?.let { flow.demo(it) }
            connecting.flow = flow
            connecting.onClose = { flow.leave() }
        }
    }
    val close = { model.connecting = null }
    val back: () -> Unit = {
        when {
            flow.busy -> {}
            flow.path.isEmpty() || flow.finished && flow.path.last() == ConnectStep.Progress -> close()
            flow.failed != null && flow.path.last() == ConnectStep.Progress -> close()
            else -> flow.path = flow.path.dropLast(1)
        }
    }
    BackHandler(onBack = back)
    Box(Modifier.fillMaxSize().background(C.paper)) {
        when (flow.path.lastOrNull()) {
            null -> if (flow.again == null) WaysStep(flow, back) else NearbyStep(model, flow, back)
            ConnectStep.Code -> PairScreen(model, "", dismiss = back, done = close)
            ConnectStep.Board -> BoardPage(model, back, done = close)
            ConnectStep.Nearby -> NearbyStep(model, flow, back)
            ConnectStep.ToyNotice -> ToyNoticeStep(flow, back)
            ConnectStep.Confirm -> ConfirmStep(flow, back)
            ConnectStep.Wifi -> WifiStep(flow, back)
            ConnectStep.Progress -> ProgressStep(model, flow, close)
        }
        ToastHost(model, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 150.dp, start = 24.dp, end = 24.dp))
    }
}

@Composable
private fun StepColumn(bottom: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().imePadding()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
            content()
        }
        if (bottom != null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 12.dp).navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                bottom()
            }
        }
    }
}

@Composable
private fun WaysStep(flow: ConnectFlow, back: () -> Unit) {
    val context = LocalContext.current
    Column(Modifier.fillMaxSize()) {
        PageBar(tr("Подключить устройство"), back)
        StepColumn {
            Text(tr("Игрушка, лампа или своя плата, которая светится, когда о тебе думают, или отправляет сердечко по кнопке."),
                color = C.muted, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 4.dp))
            Group(header = tr("Как подключить"),
                footer = tr("По Bluetooth подключаются и платы с Wi-Fi, и игрушки без него: такие получают сердечки через этот телефон.")) {
                Way(Icons.Filled.Bluetooth, C.link, tr("Рядом, по Bluetooth"), tr("Устройство рядом с тобой. Wi-Fi передадим ему сами"), best = true) {
                    flow.path = flow.path + ConnectStep.Nearby
                }
                RowDivider()
                Way(Icons.Filled.Pin, C.ink, tr("Код на шесть цифр"), tr("Часы и лампы, у которых есть экран")) { flow.path = flow.path + ConnectStep.Code }
                RowDivider()
                Way(Icons.Filled.Memory, C.ink, tr("Своя плата с токеном"), tr("Токен вставляют в прошивку вручную")) { flow.path = flow.path + ConnectStep.Board }
            }
            Group {
                GroupRow(onClick = { openPage(context, Config.SITE + "/docs", Color(0xFFFFFBF6)) }) {
                    Icon(Icons.AutoMirrored.Outlined.MenuBook, null, tint = C.link); Spacer(Modifier.width(12.dp))
                    Text(tr("Как подключить свою плату"), color = C.link, fontSize = 16.sp)
                }
            }
        }
    }
}

@Composable
private fun Way(icon: ImageVector, tint: Color, title: String, sub: String, best: Boolean = false, onClick: () -> Unit) {
    GroupRow(onClick = onClick) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).background(tint.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = C.ink, fontSize = 17.sp)
            Text(sub, color = C.muted, fontSize = 13.sp)
            if (best) {
                Text(tr("Проще всего"), color = C.ok, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(C.ok.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 2.dp))
            }
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = C.faint)
    }
}

/** «Ищем рядом»: Love Around devices in setup mode, only the very near. */
@Composable
private fun NearbyStep(model: AppModel, flow: ConnectFlow, back: () -> Unit) {
    val context = LocalContext.current
    val toys = model.toys
    var permitted by remember { mutableStateOf(toys.demo || ToyCenter.permitted(context)) }
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permitted = ToyCenter.permitted(context)
        refused = !permitted
        if (permitted) toys.search()
    }
    LaunchedEffect(Unit) { if (permitted) toys.search() }
    // Back from Android's settings: the answer may have changed there.
    LifecycleResumeEffect(Unit) {
        if (!toys.demo) {
            val now = ToyCenter.permitted(context)
            if (now && !permitted) {
                permitted = true
                toys.search()
            } else {
                toys.refreshRadio()
            }
        }
        onPauseOrDispose {}
    }
    // Before Android 12 a Bluetooth search finds nothing with location switched off.
    val locationOff = !toys.demo && Build.VERSION.SDK_INT < 31 &&
        context.getSystemService(android.location.LocationManager::class.java)?.let { !LocationManagerCompat.isLocationEnabled(it) } == true
    val oldNote = tr("На этой версии Android поиск по Bluetooth работает только с доступом к геолокации и включённой геолокацией. Где ты, мы не узнаём.")
    Column(Modifier.fillMaxSize()) {
        PageBar(if (flow.again == null) tr("Ищем рядом") else tr("Настроить заново"), back)
        StepColumn {
            Group(background = C.well) {
                GroupRow {
                    Icon(Icons.Filled.RadioButtonChecked, null, tint = C.link, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.width(14.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(tr("Новое устройство просто включи: первые 5 минут кнопка не нужна."), color = C.ink, fontSize = 15.sp)
                        Text(tr("Включено давно? Зажми на нём кнопку, пока не загорится белый свет или не заполнится полоска на экране. Держи не дольше 12 секунд."), color = C.muted, fontSize = 14.sp)
                    }
                }
            }
            val searching = permitted && (toys.radio == ToyCenter.Radio.On || toys.radio == ToyCenter.Radio.Unknown)
            Column {
                Row(Modifier.padding(start = 16.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Устройства рядом"), color = C.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    if (searching) {
                        Spacer(Modifier.width(8.dp))
                        CircularProgressIndicator(color = C.muted, strokeWidth = 2.dp, modifier = Modifier.size(13.dp))
                    }
                }
                Group(footer = flow.problem ?: tr("Показываем только устройства Love Around, которые сейчас ждут настройки, и только совсем близкие."),
                    footerColor = if (flow.problem != null) C.danger else null) {
                    when {
                        !permitted -> {
                            GroupRow {
                                Text(when {
                                    refused -> tr("Love Around не может пользоваться Bluetooth. Разреши это в настройках телефона.")
                                    Build.VERSION.SDK_INT < 31 -> oldNote
                                    else -> tr("Чтобы найти устройство рядом, Love Around нужен доступ к Bluetooth.")
                                }, color = if (refused) C.danger else C.ink, fontSize = 15.sp)
                            }
                            RowDivider()
                            GroupRow(onClick = { ask.launch(ToyCenter.permissions) }) { Text(tr("Разрешить"), color = C.link, fontSize = 16.sp) }
                            if (refused) {
                                RowDivider()
                                GroupRow(onClick = {
                                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                }) { Text(tr("Открыть настройки"), color = C.link, fontSize = 16.sp) }
                            }
                        }
                        toys.radio == ToyCenter.Radio.Off ->
                            GroupRow { Text(tr("Bluetooth выключен. Включи его в шторке или в настройках телефона."), color = C.danger, fontSize = 15.sp) }
                        toys.radio == ToyCenter.Radio.NoPermission ->
                            GroupRow { Text(tr("Love Around не может пользоваться Bluetooth. Разреши это в настройках телефона."), color = C.danger, fontSize = 15.sp) }
                        toys.radio == ToyCenter.Radio.Unsupported ->
                            GroupRow { Text(tr("На этом устройстве нет Bluetooth."), color = C.muted, fontSize = 15.sp) }
                        else -> {
                            if (locationOff) {
                                GroupRow { Text(oldNote, color = C.danger, fontSize = 15.sp) }
                                RowDivider()
                            }
                            if (toys.found.isEmpty()) GroupRow { Text(tr("Пока никого. Поднеси телефон к устройству."), color = C.muted, fontSize = 15.sp) }
                            toys.found.forEachIndexed { i, found ->
                                if (i > 0) RowDivider()
                                FoundRow(found, connecting = flow.connectingTo == found.id, enabled = flow.connectingTo == null) { flow.pick(found) }
                            }
                        }
                    }
                }
            }
            if (model.offersSample && flow.again == null) {
                Group(footer = tr("Нет устройства под рукой? В примере плата и игрушка выдуманные: можно пройти все шаги и поменять настройки. Только в тестовых сборках.")) {
                    GroupRow(onClick = { model.openSample() }) {
                        Icon(Icons.Filled.PlayCircle, null, tint = C.link); Spacer(Modifier.width(12.dp))
                        Text(tr("Посмотреть на примере"), color = C.link, fontSize = 16.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun FoundRow(found: ToyCenter.Found, connecting: Boolean, enabled: Boolean, onClick: () -> Unit) {
    GroupRow(onClick = onClick, enabled = enabled) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(if (found.toy) C.heartSoft else C.well), contentAlignment = Alignment.Center) {
            Icon(if (found.toy) Icons.Filled.Favorite else Icons.Filled.Memory, null, tint = if (found.toy) C.heart else C.muted, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(found.name, color = C.ink, fontSize = 17.sp)
            Text((if (found.toy) tr("Игрушка без Wi-Fi") else tr("Плата с Wi-Fi")) + " · " + (if (found.veryNear) tr("совсем рядом") else tr("в паре метров")),
                color = C.muted, fontSize = 13.sp)
        }
        if (connecting) CircularProgressIndicator(color = C.link, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
        else Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = C.faint)
    }
}

/** A green note with a shield: what stays private. */
@Composable
private fun ShieldNote(text: String) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.ok.copy(alpha = 0.14f)).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Shield, null, tint = C.ok, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Text(text, color = C.ok, fontSize = 14.sp)
    }
}

/**
 * Before a toy without Wi-Fi pairs: what it needs from this phone, and
 * what Android is about to ask.
 */
@Composable
private fun ToyNoticeStep(flow: ConnectFlow, back: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        PageBar("", back)
        StepColumn(bottom = {
            WideButton(if (flow.pairing) tr("Подключаем…") else tr("Понятно, дальше"), { flow.pairToy() }, enabled = !flow.pairing)
        }) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(56.dp).clip(RoundedCornerShape(16.dp)).background(C.well), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Smartphone, null, tint = C.ink, modifier = Modifier.size(28.dp))
                    }
                    Icon(Icons.Filled.MoreHoriz, null, tint = C.muted)
                    Box(Modifier.size(56.dp).clip(CircleShape).background(C.heartSoft), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Favorite, null, tint = C.heart, modifier = Modifier.size(28.dp))
                    }
                }
                Text(flow.picked?.name ?: "", color = C.ink, fontSize = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                Text(tr("У него нет Wi-Fi. Сердечки ему будет передавать этот телефон."), color = C.muted, fontSize = 15.sp, textAlign = TextAlign.Center)
            }
            Group(header = tr("Сердечки дойдут, когда")) {
                for ((i, row) in listOf(Icons.Filled.Wifi to tr("Телефон рядом, в нескольких метрах"),
                    Icons.Filled.Bluetooth to tr("Bluetooth на телефоне включён"),
                    Icons.Filled.Bedtime to tr("Тихие часы и пауза — как у этого телефона")).withIndex()) {
                    if (i > 0) RowDivider()
                    GroupRow {
                        Icon(row.first, null, tint = C.link, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(14.dp))
                        Text(row.second, color = C.ink, fontSize = 16.sp)
                    }
                }
            }
            ShieldNote(tr("Сейчас телефон предложит сопряжение с устройством: согласись. Оно получает от телефона только сердечки Love Around."))
            flow.problem?.let { Text(it, color = C.danger, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 16.dp)) }
            if (flow.stalePairing) {
                val context = LocalContext.current
                TextButton({ context.startActivity(Hints.bluetoothSettings()) }) {
                    Text(tr("Открыть настройки Bluetooth"), color = C.link, fontSize = 16.sp)
                }
            }
        }
    }
}

/** What the device is and what it asks for, before anything is made. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConfirmStep(flow: ConnectFlow, back: () -> Unit) {
    val about = flow.about ?: DeviceAbout()
    val wants = about.wants ?: listOf("receive")
    fun chip(part: DevicePart): String {
        val title = about.title(part)
        val leds = part.leds
        return if (part.known == PartKind.Light && leds != null && leds > 1) title + " · " + tr("светодиодов: {n}", "n" to leds.toString()) else title
    }
    Column(Modifier.fillMaxSize()) {
        PageBar("", back)
        StepColumn(bottom = {
            WideButton(if (flow.asToy) tr("Подключить") else tr("Дальше: Wi-Fi"), {
                when {
                    flow.isToy -> flow.connectToy()
                    flow.throughPhone -> flow.connectThroughPhone()
                    else -> flow.path = flow.path + ConnectStep.Wifi
                }
            })
            Text(tr("Подключай только своё устройство, которое стоит перед тобой."), color = C.muted, fontSize = 13.sp, textAlign = TextAlign.Center)
        }) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(72.dp).clip(RoundedCornerShape(20.dp)).background(C.heartSoft), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Favorite, null, tint = C.heart, modifier = Modifier.size(36.dp))
                }
                Text(about.model ?: flow.picked?.name ?: "", color = C.ink, fontSize = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                val firmware = about.firmware?.let { tr("Прошивка {version}", "version" to it) }
                val link = if (flow.offersChoice) null else if (flow.isToy) tr("через этот телефон") else tr("через Wi-Fi")
                Text(listOfNotNull(firmware, link).joinToString(" · "), color = C.muted, fontSize = 14.sp, textAlign = TextAlign.Center)
            }
            Group(header = tr("Оно хочет"), footer = tr("Потом это можно только сузить в карточке устройства.")) {
                val rows = listOfNotNull(
                    (tr("Получать сердечки") to tr("Отзывается, когда о тебе думают")).takeIf { "receive" in wants },
                    (tr("Отправлять сердечки") to tr("По кнопке. Увидит имена близких из твоей книги")).takeIf { "send" in wants })
                rows.forEachIndexed { i, (title, sub) ->
                    if (i > 0) RowDivider()
                    GroupRow {
                        Icon(Icons.Filled.CheckCircle, null, tint = C.link, modifier = Modifier.size(24.dp)); Spacer(Modifier.width(12.dp))
                        Column {
                            Text(title, color = C.ink, fontSize = 17.sp)
                            Text(sub, color = C.muted, fontSize = 14.sp)
                        }
                    }
                }
            }
            if (about.shownParts.isNotEmpty()) {
                Column {
                    Text(tr("Из чего оно"), color = C.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 16.dp, bottom = 6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (part in about.shownParts) {
                            Text(chip(part), color = C.ink, fontSize = 15.sp,
                                modifier = Modifier.clip(RoundedCornerShape(50)).background(C.well).padding(horizontal = 12.dp, vertical = 8.dp))
                        }
                    }
                }
            }
            if (flow.offersChoice) {
                Group(header = tr("Как ему связываться"), footer = tr("Поменять потом можно, только подключив его заново.")) {
                    LinkWay(Icons.Filled.Wifi, tr("По Wi-Fi"), tr("Работает само, даже когда тебя нет рядом"), !flow.throughPhone) { flow.throughPhone = false }
                    RowDivider()
                    LinkWay(Icons.Filled.Smartphone, tr("Через этот телефон"), tr("Без Wi-Fi: сердечки идут через телефон, пока он рядом"), flow.throughPhone) {
                        flow.throughPhone = true
                    }
                }
            }
            if (flow.again == null) {
                Group(header = tr("Название")) {
                    OutlinedTextField(flow.name, { flow.name = it }, placeholder = { Text(tr("Например, Котик на полке"), color = C.faint) }, singleLine = true,
                        colors = fieldColors(), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun LinkWay(icon: ImageVector, title: String, sub: String, picked: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.RadioButton, onClick = onClick).semantics { selected = picked }
        .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = C.link, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = C.ink, fontSize = 17.sp)
            Text(sub, color = C.muted, fontSize = 14.sp)
        }
        Spacer(Modifier.width(8.dp))
        Icon(if (picked) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null, tint = if (picked) C.link else C.muted, modifier = Modifier.size(24.dp))
    }
}

/**
 * «Wi-Fi»: the networks the board itself sees, and the password, which
 * goes straight to the board, encrypted.
 */
@Composable
private fun WifiStep(flow: ConnectFlow, back: () -> Unit) {
    var shown by remember { mutableStateOf(false) }
    val ready = flow.ssid.trim().isNotEmpty() && (!flow.chosenSecured || flow.password.length >= 8)
    LaunchedEffect(Unit) { if (flow.networks.isEmpty()) flow.lookForNetworks() }
    Column(Modifier.fillMaxSize()) {
        PageBar("Wi-Fi", back)
        StepColumn(bottom = { WideButton(tr("Подключить"), { if (ready) flow.connectBoard() }, enabled = ready, modifier = Modifier.alpha(if (ready) 1f else 0.5f)) }) {
            Text(tr("Через какую сеть «{name}» будет выходить в интернет. Эти сети оно видит само.", "name" to flow.name),
                color = C.muted, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 4.dp))
            Group(header = tr("Сети рядом с устройством"), footer = tr("Видны только сети 2,4 ГГц: сети 5 ГГц такие платы не ловят.")) {
                if (flow.lookingForNetworks && flow.networks.isEmpty()) {
                    GroupRow {
                        CircularProgressIndicator(color = C.link, strokeWidth = 2.dp, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(10.dp))
                        Text(tr("Устройство ищет сети…"), color = C.muted, fontSize = 16.sp)
                    }
                    RowDivider()
                }
                for (network in flow.networks) {
                    val on = !flow.otherNetwork && flow.ssid == network.ssid
                    GroupRow(onClick = { flow.otherNetwork = false; flow.ssid = network.ssid }) {
                        Box(Modifier.size(20.dp)) { if (on) Icon(Icons.Filled.Check, null, tint = C.link, modifier = Modifier.size(20.dp)) }
                        Spacer(Modifier.width(10.dp))
                        Text(network.ssid, color = C.ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
                        if (network.secured) { Icon(Icons.Filled.Lock, null, tint = C.muted, modifier = Modifier.size(14.dp)); Spacer(Modifier.width(8.dp)) }
                        Icon(when (network.bars) { 4 -> Icons.Filled.SignalWifi4Bar; 3 -> Icons.Filled.NetworkWifi3Bar; 2 -> Icons.Filled.NetworkWifi2Bar; else -> Icons.Filled.NetworkWifi1Bar },
                            null, tint = C.muted, modifier = Modifier.size(20.dp))
                    }
                    RowDivider()
                }
                GroupRow(onClick = { flow.otherNetwork = true; flow.ssid = "" }) { Text(tr("Другая сеть…"), color = C.link, fontSize = 16.sp) }
                if (flow.otherNetwork) {
                    OutlinedTextField(flow.ssid, { flow.ssid = it }, placeholder = { Text(tr("Название сети"), color = C.faint) }, singleLine = true,
                        colors = fieldColors(), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth())
                }
            }
            if (flow.chosenSecured) {
                Group(header = if (flow.ssid.isEmpty()) tr("Пароль") else tr("Пароль от {name}", "name" to flow.ssid),
                    footer = flow.wifiProblem, footerColor = C.danger) {
                    OutlinedTextField(flow.password, { flow.password = it }, placeholder = { Text(tr("Пароль"), color = C.faint) }, singleLine = true,
                        colors = fieldColors(),
                        visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                        trailingIcon = {
                            IconButton({ shown = !shown }) {
                                Icon(if (shown) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, if (shown) tr("Скрыть пароль") else tr("Показать пароль"), tint = C.muted)
                            }
                        },
                        modifier = Modifier.fillMaxWidth())
                }
            } else {
                flow.wifiProblem?.let { Text(it, color = C.danger, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 16.dp)) }
            }
            ShieldNote(tr("Пароль уходит прямо в устройство, зашифрованным. На наш сервер он не попадает."))
        }
    }
}

/** The last step: what is done and what is being done; then «Пробное сердечко» and «Настроить». */
@Composable
private fun ProgressStep(model: AppModel, flow: ConnectFlow, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val steps = if (flow.asToy) listOf(tr("Связались по Bluetooth"), tr("Добавлено в твой аккаунт"), tr("Настройки записаны в устройство"))
    else listOf(if (flow.ssid.isEmpty()) tr("Подключилось к Wi-Fi") else tr("Подключилось к {name}", "name" to flow.ssid),
        if (flow.again == null) tr("Добавлено в твой аккаунт") else tr("Получило новый ключ"), tr("Вышло на связь"))
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (flow.failed != null) TextButton(close) { Text(tr("Отмена"), color = C.link, fontSize = 16.sp) }
            Spacer(Modifier.weight(1f))
            if (flow.finished) TextButton(close) { Text(tr("Готово"), color = C.link, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
        }
        StepColumn(bottom = {
            val device = flow.made
            if (flow.finished && device != null) {
                WideButton(tr("Пробное сердечко"), { scope.launch { model.preview(model.devices.firstOrNull { it.id == device.id } ?: device) } },
                    filled = false, icon = Icons.Filled.Favorite, iconTint = C.heart)
                WideButton(tr("Настроить"), {
                    model.tab = AppModel.Tab.Toys
                    model.toysPath = listOf(device.id)
                    close()
                })
            } else if (flow.failed != null) {
                if (flow.stalePairing) {
                    val context = LocalContext.current
                    WideButton(tr("Открыть настройки Bluetooth"), { context.startActivity(Hints.bluetoothSettings()) }, filled = false)
                }
                WideButton(tr("Начать заново"), { flow.startOver() })
            }
        }) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(96.dp).clip(CircleShape).background(C.heartSoft), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Favorite, null, tint = C.heart, modifier = Modifier.size(46.dp))
                }
                Text(if (flow.finished) tr("«{name}» подключено", "name" to flow.name) else tr("Подключаем «{name}»…", "name" to flow.name),
                    color = C.ink, fontSize = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                if (flow.finished) {
                    Text(if (flow.asToy) tr("Сердечки ему будет передавать этот телефон, пока он рядом.") else tr("Теперь оно в сети само, телефон ему больше не нужен."),
                        color = C.muted, fontSize = 15.sp, textAlign = TextAlign.Center)
                }
            }
            Group(footer = flow.failed ?: if (!flow.asToy && !flow.finished) tr("Не подошёл пароль? Вернём на шаг с Wi-Fi, а в аккаунте ничего лишнего не останется.") else null,
                footerColor = if (flow.failed != null) C.danger else null) {
                steps.forEachIndexed { i, text ->
                    if (i > 0) RowDivider()
                    val mark = flow.marks[i]
                    GroupRow {
                        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                            when (mark) {
                                ConnectFlow.Mark.Done -> Icon(Icons.Filled.CheckCircle, null, tint = C.ok, modifier = Modifier.size(22.dp))
                                ConnectFlow.Mark.Doing -> CircularProgressIndicator(color = C.link, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                                ConnectFlow.Mark.Waiting -> Icon(Icons.Filled.RadioButtonUnchecked, null, tint = C.faint, modifier = Modifier.size(22.dp))
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(text, color = if (mark == ConnectFlow.Mark.Waiting) C.muted else C.ink, fontSize = 16.sp)
                    }
                }
            }
        }
    }
}

/**
 * The whole app on a made-up account, over the real one: a tester without
 * a board or a toy connects made-up ones and turns their settings. Nothing
 * here reaches the network, the radio or the real account.
 */
@Composable
fun SampleScreen(sample: AppModel, close: () -> Unit) {
    BackHandler(onBack = close)
    // «Выйти» in the example ends it: its sign-in page would sign the real app in.
    if (!sample.signedIn) {
        LaunchedEffect(Unit) { close() }
        return
    }
    Column(Modifier.fillMaxSize().background(C.paper)) {
        Row(Modifier.fillMaxWidth().background(C.star.copy(alpha = 0.22f)).statusBarsPadding().padding(start = 16.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.TheaterComedy, null, tint = C.ink, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(tr("Это пример: люди и устройства выдуманные"), color = C.ink, fontSize = 13.sp, modifier = Modifier.weight(1f))
            TextButton(close) { Text(tr("Закрыть"), color = C.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
        }
        // The banner took the status bar's room: the pages below don't leave it again.
        Box(Modifier.weight(1f).consumeWindowInsets(WindowInsets.statusBars)) { Root(sample, askNotifications = {}) }
    }
}
