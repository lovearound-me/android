package me.lovearound.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.lovearound.android.AppModel
import me.lovearound.android.ButtonTarget
import me.lovearound.android.Catalog
import me.lovearound.android.Contact
import me.lovearound.android.Device
import me.lovearound.android.DeviceBook
import me.lovearound.android.DeviceChange
import me.lovearound.android.DevicePart
import me.lovearound.android.Palette
import me.lovearound.android.PartKind
import me.lovearound.android.Strings
import me.lovearound.android.asBool
import me.lovearound.android.asInt
import me.lovearound.android.asText
import me.lovearound.android.at
import me.lovearound.android.isApplied
import me.lovearound.android.cyclesFavorites
import me.lovearound.android.known
import me.lovearound.android.people
import me.lovearound.android.preview
import me.lovearound.android.setValue
import me.lovearound.android.shownParts
import me.lovearound.android.throughPhone
import me.lovearound.android.title
import me.lovearound.android.tr
import me.lovearound.android.value
import java.util.Locale

val PartKind.icon: ImageVector
    get() = when (this) {
        PartKind.Light -> Icons.Filled.Lightbulb
        PartKind.Sound -> Icons.AutoMirrored.Filled.VolumeUp
        PartKind.Vibration -> Icons.Filled.Vibration
        PartKind.Motion -> Icons.AutoMirrored.Filled.DirectionsWalk
        PartKind.Switch -> Icons.Filled.Power
        PartKind.Screen -> Icons.Filled.Smartphone
        PartKind.Button -> Icons.Filled.RadioButtonChecked
    }

val PartKind.tint: Color
    @Composable get() = when (this) {
        PartKind.Light -> C.star
        PartKind.Sound -> C.indigo
        PartKind.Vibration -> C.heart
        PartKind.Motion -> C.ok
        PartKind.Switch -> C.link
        PartKind.Screen -> C.muted
        PartKind.Button -> C.link
    }

/** Reads and writes one part's settings. */
private class PartSetter(val model: AppModel, val device: Device, val part: DevicePart) {
    fun has(setting: String) = part.has(setting)
    fun value(setting: String): JsonElement = device.value(part, setting)
    fun put(setting: String, value: JsonElement) = model.setValue(device.id, part, setting, value)
    fun put(setting: String, value: String) = put(setting, JsonPrimitive(value))
    fun put(setting: String, value: Int) { if (value != int(setting)) put(setting, JsonPrimitive(value)) }
    fun put(setting: String, value: Boolean) = put(setting, JsonPrimitive(value))

    /**
     * One field of the night light. The other is as the model has it now, not
     * as last drawn: two changes may come within a frame. Off by now, it stays off.
     */
    fun putNight(field: String, value: JsonElement) {
        val now = model.devices.firstOrNull { it.id == device.id }?.value(part, "idle") as? JsonObject ?: return
        if (now.at("brightness").asInt == null || now[field] == value) return
        val color = now["color"]?.asText ?: Catalog.PINK  // none, or null: what the row shows
        put("idle", JsonObject(now + ("color" to JsonPrimitive(color)) + (field to value)))
    }

    /** The night light on or off; on, it is as it was before, or the heart's color, dim. */
    fun switchNight(on: Boolean) {
        val now = model.devices.firstOrNull { it.id == device.id }?.value(part, "idle")
        if (!on) {
            (now as? JsonObject)?.takeIf { it.at("brightness").asInt != null }?.let { model.nightLights.remember(device.id, part.id, it) }
            put("idle", "off")
            return
        }
        val last = model.nightLights.last(device.id, part.id)
        val color = listOf(last?.at("color")?.asText, text("color")).firstOrNull { it != null && Catalog.argb(it) != null } ?: Catalog.PINK
        put("idle", buildJsonObject {
            put("color", color)
            put("brightness", last?.at("brightness")?.asInt?.coerceIn(1, 100) ?: 10)
        })
    }

    fun bool(setting: String) = value(setting).asBool ?: false
    fun int(setting: String) = value(setting).asInt ?: 0
    fun text(setting: String) = value(setting).asText ?: ""
}

/**
 * A part's page, drawn from the catalog: only the settings the device
 * listed for it. A change shows at once and goes to the server a moment
 * later; the line on top says whether the device has it yet.
 */
@Composable
fun PartPage(model: AppModel, id: String, partId: String, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val device = model.devices.firstOrNull { it.id == id }
    val part = device?.about?.shownParts?.firstOrNull { it.id == partId }
    val kind = part?.known
    Column(Modifier.fillMaxSize().background(C.paper)) {
        PageBar(if (part != null) device.about?.title(part) ?: "" else "", back)
        if (device == null || part == null || kind == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(tr("Этого устройства уже нет"), color = C.muted) }
            return@Column
        }
        val its = PartSetter(model, device, part)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
            AppliedLine(model, device)
            when (kind) {
                PartKind.Light -> LightPage(its)
                PartKind.Sound -> SoundPage(its)
                PartKind.Vibration -> VibrationPage(its)
                PartKind.Motion -> MotionPage(its)
                PartKind.Switch -> SwitchPage(its)
                PartKind.Screen -> ScreenPage(its)
                PartKind.Button -> ButtonPage(its)
            }
        }
        if (kind != PartKind.Button) {
            WideButton(tr("Пробное сердечко"), { scope.launch { model.preview(model.devices.firstOrNull { it.id == id } ?: device) } },
                icon = Icons.Filled.Favorite, modifier = Modifier.padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 12.dp))
        }
    }
}

/** «Настройки применены», or that the change waits for the device. */
@Composable
fun AppliedLine(model: AppModel, device: Device) {
    if (device.isApplied) {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Check, null, tint = C.ok, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(tr("Настройки применены"), color = C.ok, fontSize = 14.sp)
        }
    } else {
        val reachable = if (device.throughPhone) device.id in model.toys.near else device.online == true
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.star.copy(alpha = 0.14f)).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Schedule, null, tint = C.star, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (reachable) tr("Передаём устройству…") else tr("Сейчас не на связи. Применится, когда устройство выйдет на связь."),
                color = C.ink, fontSize = 14.sp)
        }
    }
}

/**
 * «Свет»: two sections, each a switch with its settings under it while it is
 * on. A heart: the device's own effects, a color, brightness; a night light:
 * a color, brightness. How fast an effect goes and how long it lasts is the
 * device's own business.
 */
@Composable
private fun LightPage(its: PartSetter) {
    val on = its.bool("on")
    Group {
        Rows {
            row { SwitchRow(tr("Светиться на сердечко"), on, { its.put("on", it) }, tint = C.link) }
            if (on) {
                val effects = its.part.effects?.takeIf { its.has("effect") && it.isNotEmpty() }
                if (effects != null) row { Chips(effects, its.text("effect"), { Catalog.effect(it, its.part) }) { its.put("effect", it) } }
                // A rainbow, or an effect the device says so of, has its own colors: none to pick.
                if (its.has("color") && (effects == null || Catalog.usesColor(its.text("effect"), its.part))) {
                    row { ColorRow(tr("Цвет"), its.text("color"), random = true) { its.put("color", it) } }
                }
                if (its.has("brightness")) row { LevelRow(tr("Яркость"), its.int("brightness"), 1..100, percent = true) { its.put("brightness", it) } }
                if (its.has("auto_brightness")) row {
                    SwitchRow(tr("Яркость по освещению"), its.bool("auto_brightness"), { its.put("auto_brightness", it) }, tint = C.link)
                }
            }
        }
    }
    if (its.has("idle")) {
        val idle = its.value("idle")
        val level = idle.at("brightness").asInt
        Group {
            Rows {
                row {
                    SwitchRow(tr("Ночник между сердечками"), level != null, { its.switchNight(it) }, tint = C.link)
                }
                if (level != null) {
                    row { ColorRow(tr("Цвет ночника"), idle.at("color").asText ?: Catalog.PINK) { its.putNight("color", JsonPrimitive(it)) } }
                    row { LevelRow(tr("Яркость ночника"), level, 1..100, percent = true) { its.putNight("brightness", JsonPrimitive(it)) } }
                }
            }
        }
    }
}

/**
 * A color: the one it has now; a tap opens the twelve under it, another
 * closes them. With `random`, also a different one for every heart.
 */
@Composable
private fun ColorRow(title: String, color: String, random: Boolean = false, set: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val index = Catalog.index(color)
    val any = random && color == "random"
    GroupRow(Modifier.semantics {
        role = Role.Button
        // TalkBack says «expanded» or «collapsed» by which of the two is offered.
        if (open) collapse { open = false; true } else expand { open = true; true }
    }, onClick = { open = !open }) {
        Text(title, color = C.ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        val name = if (any) tr("Случайный цвет") else index?.let { Palette.all[it].name } ?: color.takeIf { Catalog.argb(it) != null }
        val dot = Modifier.size(22.dp).clip(CircleShape).semantics { if (name != null) contentDescription = name }
        Box(if (any) dot.background(anyColor) else dot.background(Color(Catalog.argb(color) ?: Palette.all[1].argb)))
        Spacer(Modifier.width(8.dp))
        Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null, tint = C.faint)
    }
    if (open) {
        // They may open below the screen's edge, as if the tap did nothing.
        val view = remember { BringIntoViewRequester() }
        LaunchedEffect(view) { withFrameNanos {}; view.bringIntoView() }
        Column(Modifier.bringIntoViewRequester(view)) {
            ColorSwatches(index ?: -1, { set(Catalog.hex(it)) })
            if (random) CheckRow(tr("Случайный цвет"), any, { set("random") }) {
                Box(Modifier.size(22.dp).clip(CircleShape).background(anyColor))
                Spacer(Modifier.width(10.dp))
            }
        }
    }
}

private val anyColor = Brush.sweepGradient(
    listOf(0xFFF07A62, 0xFFE5A93B, 0xFF6FAE7C, 0xFF3FB3A8, 0xFF4E9BD8, 0xFF9B83DD, 0xFFE86A9A, 0xFFF07A62).map { Color(it) })

@Composable
private fun SoundPage(its: PartSetter) {
    Group { SwitchRow(tr("Звук на сердечко"), its.bool("on"), { its.put("on", it) }, tint = C.link) }
    val melodies = its.part.melodies?.takeIf { its.has("melody") && it.isNotEmpty() }
    if (melodies != null || its.has("volume")) {
        Group {
            Rows {
                if (melodies != null) row { Chips(melodies, its.text("melody"), Catalog::melody) { its.put("melody", it) } }
                if (its.has("volume")) row { LevelRow(tr("Громкость"), its.int("volume"), 0..100, percent = true) { its.put("volume", it) } }
            }
        }
    }
}

@Composable
private fun VibrationPage(its: PartSetter) {
    Group { SwitchRow(tr("Вибрировать на сердечко"), its.bool("on"), { its.put("on", it) }, tint = C.link) }
    if (its.has("pattern") || its.has("strength")) {
        Group {
            Rows {
                if (its.has("pattern")) row { Chips(listOf("one", "two", "heartbeat"), its.text("pattern"), Catalog::pattern) { its.put("pattern", it) } }
                if (its.has("strength")) row { LevelRow(tr("Сила"), its.int("strength"), 1..100, percent = true) { its.put("strength", it) } }
            }
        }
    }
}

@Composable
private fun MotionPage(its: PartSetter) {
    Group { SwitchRow(tr("Двигаться на сердечко"), its.bool("on"), { its.put("on", it) }, tint = C.link) }
    if (its.has("speed") || its.has("times")) {
        Group {
            Rows {
                if (its.has("speed")) row { LevelRow(tr("Скорость"), its.int("speed"), 1..100) { its.put("speed", it) } }
                if (its.has("times")) row { StepRow(tr("Сколько раз"), its.int("times"), 1..10, { "×$it" }) { its.put("times", it) } }
            }
        }
    }
}

@Composable
private fun SwitchPage(its: PartSetter) {
    Group { SwitchRow(tr("Включаться на сердечко"), its.bool("on"), { its.put("on", it) }, tint = C.link) }
    if (its.has("mode") || its.has("duration")) {
        Group {
            Rows {
                if (its.has("mode")) row { Chips(listOf("on", "blink"), its.text("mode"), Catalog::switchMode) { its.put("mode", it) } }
                if (its.has("duration")) row { StepRow(tr("На сколько"), its.int("duration"), 1..600, Catalog::seconds) { its.put("duration", it) } }
            }
        }
    }
}

@Composable
private fun ScreenPage(its: PartSetter) {
    val effects = its.part.effects?.takeIf { its.has("effect") && it.isNotEmpty() }
    if (its.has("brightness") || effects != null) {
        Group(header = tr("Когда приходит сердечко")) {
            Rows {
                if (its.has("brightness")) row { LevelRow(tr("Яркость"), its.int("brightness"), 1..100, percent = true) { its.put("brightness", it) } }
                if (effects != null) row { Chips(effects, its.text("effect"), { Catalog.effect(it, its.part) }) { its.put("effect", it) } }
            }
        }
    }
    if (its.has("idle_view")) {
        Group(header = tr("Между сердечками")) {
            Chips(listOf("clock", "heart", "off"), its.text("idle_view"), Catalog::idleView) { its.put("idle_view", it) }
        }
    }
    if (its.has("sleep_after")) {
        Group(header = tr("Гаснет через")) {
            Chips(listOf("10", "60", "300", "0"), (its.value("sleep_after").asInt ?: 60).toString(), { Catalog.sleepAfter(it.toIntOrNull() ?: 0) }) {
                its.put("sleep_after", it.toIntOrNull() ?: 60)
            }
        }
    }
    if (its.has("rotate")) {
        Group(header = tr("Поворот")) {
            Chips(listOf("0", "90", "180", "270"), (its.value("rotate").asInt ?: 0).toString(), { "$it°" }) { its.put("rotate", it.toIntOrNull() ?: 0) }
        }
    }
    if (its.has("lang")) {
        // The site's languages, and the one the screen has if it is another.
        val now = its.text("lang")
        val languages = if (now.isEmpty() || now in Strings.languages) Strings.languages else Strings.languages + now
        Group(header = tr("Язык")) {
            Chips(languages, now, { code ->
                val locale = Locale.forLanguageTag(code)
                locale.getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }.ifEmpty { code }
            }) { its.put("lang", it) }
        }
    }
}

/**
 * Each gesture can send directly, let the board cycle through favorites, or do nothing.
 */
@Composable
private fun ButtonPage(its: PartSetter) {
    val people = its.device.people(its.model.contacts)
    val gestures = listOf("press" to tr("Короткое нажатие"), "long_press" to tr("Долгое нажатие"), "double_press" to tr("Двойное нажатие"))
        .filter { its.has(it.first) }
    val sends = its.device.sends
    val note = if (!sends) tr("Сейчас устройство не отправляет сердечки. Включить можно в «Что делает».")
    else tr("Выбрать можно из тех, кто в списке устройства («Кто в списке»).")
    for ((gesture, title) in gestures) {
        val target = ButtonTarget.of(its.value(gesture))
        Group(header = title, footer = if (gesture == gestures.last().first) note else null) {
            CheckRow(tr("Кому-нибудь на свете"), target == ButtonTarget.Anyone, { its.put(gesture, ButtonTarget.Anyone.json) }, enabled = sends)
            RowDivider()
            CheckRow(tr("Одному человеку"), target is ButtonTarget.Person, {
                if (target !is ButtonTarget.Person) people.firstOrNull()?.let { its.put(gesture, ButtonTarget.Person(it.id).json) }
            }, enabled = sends && people.isNotEmpty())
            if (target is ButtonTarget.Person) {
                // The device's people, and the one picked even if the list no longer has them.
                val shown: List<Contact> = if (people.any { it.id == target.id }) people else people + its.model.contacts.filter { it.id == target.id }
                for (contact in shown) {
                    RowDivider()
                    CheckRow(contact.label, contact.id == target.id, { its.put(gesture, ButtonTarget.Person(contact.id).json) }, enabled = sends) {
                        Spacer(Modifier.width(18.dp))
                        Box(Modifier.size(14.dp).clip(CircleShape).background(Palette.color(contact.color)))
                        Spacer(Modifier.width(10.dp))
                    }
                }
            }
            RowDivider()
            if (its.part.cyclesFavorites) {
                CheckRow(tr("Перебирать избранных"), target == ButtonTarget.Favorites,
                    { its.put(gesture, ButtonTarget.Favorites.json) }, enabled = sends,
                    hint = tr("Каждое нажатие выбирает следующего человека. Плата мигает его цветом. Пауза 3 секунды — и сердечко улетит."))
                RowDivider()
            }
            CheckRow(tr("Ничего"), target == ButtonTarget.Nothing, { its.put(gesture, JsonNull) }, enabled = sends)
        }
    }
    if (its.has("confirm")) {
        Group { SwitchRow(tr("Мигнуть, когда улетело"), its.bool("confirm"), { its.put("confirm", it) }, tint = C.link) }
    }
}

/** Rows of a group with dividers between those that are there. */
private class RowsScope {
    val rows = mutableListOf<@Composable () -> Unit>()
    fun row(content: @Composable () -> Unit) { rows += content }
}

@Composable
private fun ColumnScope.Rows(build: RowsScope.() -> Unit) {
    val scope = RowsScope().apply(build)
    scope.rows.forEachIndexed { i, row ->
        if (i > 0) RowDivider()
        row()
    }
}

/** A row that is picked or not: a check at its end. */
@Composable
fun CheckRow(title: String, picked: Boolean, onClick: () -> Unit, enabled: Boolean = true, hint: String? = null, leading: @Composable () -> Unit = {}) {
    Row(Modifier
        .fillMaxWidth()
        .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
        .semantics { selected = picked }
        .padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        leading()
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = if (enabled) C.ink else C.faint, fontSize = 16.sp, modifier = Modifier.weight(1f))
                if (picked) Icon(Icons.Filled.Check, null, tint = C.link, modifier = Modifier.size(20.dp))
            }
            if (picked && hint != null) {
                Text(hint, color = C.muted, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

/** One of a few: the device's effects, a melody, a pattern. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Chips(options: List<String>, picked: String, name: (String) -> String, pick: (String) -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (option in options) {
            val on = option == picked
            Text(name(option), color = if (on) C.paper else C.ink, fontSize = 14.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (on) C.ink else C.well)
                    .clickable(role = Role.RadioButton) { pick(option) }
                    .semantics { selected = on }
                    .padding(horizontal = 14.dp, vertical = 9.dp))
        }
    }
}

/** A slider as wide as the row; above it its name and, for brightness and the like, the percent. */
@Composable
fun LevelRow(title: String, value: Int, range: IntRange, percent: Boolean = false, set: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
        Row {
            Text(title, color = C.ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
            if (percent) Text("$value%", color = C.muted, fontSize = 15.sp, modifier = Modifier.padding(start = 12.dp))
        }
        Slider(value.coerceIn(range).toFloat(), { set(Math.round(it).coerceIn(range)) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            colors = SliderDefaults.colors(thumbColor = C.link, activeTrackColor = C.link, inactiveTrackColor = C.well),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = title })
    }
}

/** «Сколько светится − 3 с +». Seconds up to ten minutes: by one at first, then by five, by thirty. */
@Composable
fun StepRow(title: String, value: Int, range: IntRange, text: (Int) -> String, set: (Int) -> Unit) {
    val wide = range.last > 60
    val down = if (!wide || value <= 10) 1 else if (value <= 60) 5 else 30
    val up = if (!wide || value < 10) 1 else if (value < 60) 5 else 30
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = C.ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Text(text(value), color = C.muted, fontSize = 15.sp)
        Spacer(Modifier.width(10.dp))
        for ((icon, label, to) in listOf(Triple(Icons.Filled.Remove, "−", value - down), Triple(Icons.Filled.Add, "+", value + up))) {
            val next = to.coerceIn(range)
            val can = next != value
            Box(Modifier
                .padding(horizontal = 3.dp)
                .size(36.dp)
                .clip(CircleShape)
                .background(C.well)
                .clickable(enabled = can, role = Role.Button) { set(next) }
                .semantics { contentDescription = "$title $label" }, contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = if (can) C.ink else C.faint.copy(alpha = 0.5f), modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** «все из книги», «близкие», «выбранные: 3». */
fun bookLine(device: Device): String = when (val book = device.book ?: DeviceBook.All) {
    DeviceBook.All -> tr("все из книги")
    DeviceBook.Close -> tr("близкие")
    is DeviceBook.Chosen -> tr("выбранные: {n}", "n" to book.ids.size.toString())
}

/**
 * «Кто в списке»: the people the device itself sees, for its screen and
 * its button. Only a filter of what it is shown.
 */
@Composable
fun DeviceBookPage(model: AppModel, id: String, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val device = model.devices.firstOrNull { it.id == id }
    fun save(book: DeviceBook) { scope.launch { model.changeDevice(id, DeviceChange(book = book)) } }
    Column(Modifier.fillMaxSize().background(C.paper)) {
        PageBar(tr("Кто в списке"), back)
        if (device == null) return@Column
        val book = device.book ?: DeviceBook.All
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(22.dp)) {
            Group(footer = tr("Этих людей устройство видит: может показать их на экране и отправить им сердечко по кнопке. Остальных оно не знает.")) {
                CheckRow(tr("Все из книги"), book == DeviceBook.All, { save(DeviceBook.All) })
                RowDivider()
                CheckRow(tr("Только близкие"), book == DeviceBook.Close, { save(DeviceBook.Close) })
                RowDivider()
                CheckRow(tr("Выбранные"), book is DeviceBook.Chosen, {
                    if (book !is DeviceBook.Chosen) save(DeviceBook.Chosen(model.closeContacts.map { it.id }))
                })
            }
            if (book is DeviceBook.Chosen && model.contacts.isNotEmpty()) {
                Group {
                    model.contacts.forEachIndexed { i, contact ->
                        if (i > 0) RowDivider()
                        val on = contact.id in book.ids
                        CheckRow(contact.label, on, { save(DeviceBook.Chosen(if (on) book.ids - contact.id else book.ids + contact.id)) }) {
                            Box(Modifier.size(14.dp).clip(CircleShape).background(Palette.color(contact.color)))
                            Spacer(Modifier.width(10.dp))
                        }
                    }
                }
            }
        }
    }
}
