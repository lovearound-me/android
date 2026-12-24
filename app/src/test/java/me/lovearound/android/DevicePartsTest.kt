package me.lovearound.android

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Device protocol v1: what a device says of itself, its values, a toy's messages. Texts are the Russian keys here. */
class DevicePartsTest {
    private fun device(text: String): Device = json.decodeFromString(text)

    @Test fun onlyDirectPressesSend() {
        val board = device("""{"id":"d","name":"Board","capabilities":["send"],
            "values":{"btn":{"press":{"favorites":true},"long_press":{"contact":"c1"}}}}""")
        val sent = mutableListOf<String>()
        board.toyPressed("btn", "press") { sent += it.toString() }
        assertTrue(sent.isEmpty())
        board.toyPressed("btn", "long_press") { sent += it.toString() }
        assertEquals(listOf("""{"contact":"c1"}"""), sent)
    }

    @Test fun contactsFitAndRetryAfterRefusal() {
        val people = (0..44).map { Contact(it.toString(), "💚".repeat(24), close = it >= 43) }
        var calls = 0
        val cache = mutableMapOf<String, String>()
        repeat(3) { writeToyContacts("d", people, cache) { ++calls > 1 } }
        assertEquals(2, calls)
        val text = cache.getValue("d")
        val size = text.toByteArray().size
        assertTrue(size <= 4096)
        val rows = json.parseToJsonElement(text).jsonObject.getValue("contacts").jsonArray
        assertEquals(listOf("43", "44", "0", "1"), rows.take(4).map { it.at("id").asText })
        assertTrue(rows.size < 40)
        assertEquals(people.first().label, rows.last().at("label").asText)
        assertTrue(size + rows.last().toString().toByteArray().size + 1 > 4096)
    }

    @Test fun cyclingNeedsContactsButOnlyTheBoardChoosesWhoGetsTheSignal() {
        val about = DeviceAbout.from(json.parseToJsonElement("""{"parts":[
            {"kind":"button","targets":["future","favorites"]},{"kind":"screen"},
            {"kind":"button"},{"kind":"light","targets":["favorites"]}]}"""))
        assertEquals(about, DeviceAbout.from(about.toJson()))
        assertEquals(listOf(true, true, false, false), about.parts.map { it.needsContacts })
        val value = json.parseToJsonElement("""{"favorites":true}""")
        assertEquals(ButtonTarget.Favorites, ButtonTarget.of(value))
        assertEquals(value, ButtonTarget.Favorites.json)
        assertNull(ButtonTarget.Favorites.pressSignal)
        assertNull(ButtonTarget.Nothing.pressSignal)
        assertEquals(ButtonTarget.Anyone.json, ButtonTarget.Anyone.pressSignal)
        assertEquals(ButtonTarget.Person("7").json, ButtonTarget.Person("7").pressSignal)
    }

    @Test fun aboutIsReadLeniently() {
        val d = device("""{"id":"d","name":"Ring","capabilities":["receive"],"setup":"bluetooth","link":"server","online":true,
            "about":{"proto":1,"model":"heart-ring","firmware":"2.1.0","future":{"x":1},"parts":[
              {"id":"ring","kind":"light","leds":24,"settings":["on","color","warp"],"effects":["glow"]},
              {"kind":"sound"},
              {"id":"nokind"},
              {"id":"smell","kind":"scent","settings":["on"]},
              "junk"]},
            "book":["a","b"],"rev":"r2","applied":"r1","battery":80,
            "values":{"ring":{"on":true,"color":"#E86A9A","idle":{"color":"#E86A9A","brightness":10}}}}""")
        val about = d.about!!
        assertEquals("heart-ring 2.1.0", about.modelLine)
        // A part without a kind is skipped; one without an id is called by its kind; an unknown kind is kept but not shown.
        assertEquals(listOf("ring", "sound", "smell"), about.parts.map { it.id })
        assertEquals(listOf("ring", "sound"), about.shownParts.map { it.id })
        assertEquals(24, about.parts[0].leds)
        assertTrue(about.parts[0].has("color"))
        assertFalse(about.parts[1].has("on"))
        assertEquals(DeviceBook.Chosen(listOf("a", "b")), d.book)
        assertFalse(d.isApplied)
        assertTrue(d.bluetoothSetup)
        assertFalse(d.throughPhone)
        assertEquals(10, d.value(about.parts[0], "idle").at("brightness").asInt)
    }

    @Test fun aDeviceThatSaysNothingStaysPlain() {
        val d = device("""{"id":"d","name":"Lamp","kind":"lamp","capabilities":["receive"],"about":null,"book":"close"}""")
        assertNull(d.about)
        assertEquals(DeviceBook.Close, d.book)
        assertEquals(DeviceBook.All, device("""{"id":"d","name":"L","capabilities":[],"book":"all"}""").book)
        assertNull(device("""{"id":"d","name":"L","capabilities":[]}""").book)
        // What a newer server may say is not a reason to lose the list.
        assertEquals(DeviceBook.All, device("""{"id":"d","name":"L","capabilities":[],"book":{"new":1}}""").book)
    }

    @Test fun bookGoesBackAsTheServerWantsIt() {
        assertEquals("\"close\"", DeviceBook.Close.toJson().toString())
        assertEquals("""["a","b"]""", DeviceBook.Chosen(listOf("a", "b")).toJson().toString())
        assertEquals("""{"book":"all"}""", DeviceChange(book = DeviceBook.All).body().toString())
    }

    @Test fun valuesFallBackToThePlatformsDefaults() {
        val part = DevicePart("ring", "light", listOf("on", "color", "brightness", "effect"), effects = listOf("wave", "glow"))
        val d = Device("d", null, "Ring", listOf("receive"))
        assertEquals(true, d.value(part, "on").asBool)
        assertEquals(Catalog.PINK, d.value(part, "color").asText)
        assertEquals(60, d.value(part, "brightness").asInt)
        assertEquals("wave", d.value(part, "effect").asText)
        val set = d.with("ring", "brightness", JsonPrimitive(20))
        assertEquals(20, set.value(part, "brightness").asInt)
        assertEquals(60, set.with("ring", "brightness", JsonNull).value(part, "brightness").asInt)
    }

    /** Its own effects by the names it gives them, whatever else it says. */
    @Test fun aDeviceNamesItsOwnEffects() {
        val about = device("""{"id":"d","name":"Ring","capabilities":["receive"],"about":{"proto":1,"parts":[
            {"kind":"light","settings":["on","color","effect"],"effects":["glow","fireflies","aurora","storm","rainbow"],
             "effect_info":{"fireflies":{"name":"Светлячки"},"aurora":{"name":"Aurora Borealis","color":false},"glow":{"name":"X"},"storm":7}}]}}""").about!!
        val part = about.parts[0]
        assertEquals(listOf("Вспышка", "Светлячки", "Aurora Borealis", "storm", "Радуга"), part.effects!!.map { Catalog.effect(it, part) })
        assertEquals(listOf("glow", "fireflies", "storm"), part.effects!!.filter { Catalog.usesColor(it, part) })
        val aurora = Device("d", null, "Ring", listOf("receive")).with("light", "effect", JsonPrimitive("aurora"))
        assertEquals("Aurora Borealis", Catalog.summary(part, aurora, emptyList()))
        // Kept with the list on the phone.
        assertEquals("Aurora Borealis", DeviceAbout.from(about.toJson()).parts[0].effectInfo["aurora"]!!.name)
        assertFalse(DeviceAbout.from(about.toJson()).parts[0].effectInfo["aurora"]!!.color)
        assertTrue(device("""{"id":"d","name":"R","capabilities":[],"about":{"proto":1,"parts":[{"kind":"light","effect_info":[1]}]}}""")
            .about!!.parts[0].effectInfo.isEmpty())
    }

    @Test fun aPartsLineOnTheCard() {
        val ring = Demo.ring()
        val parts = ring.about!!.shownParts
        val people = listOf(Contact("2", "Мама", color = 1))
        assertEquals("розовый · сердцебиение · 60%", Catalog.summary(parts[0], ring, people))
        assertEquals("выключен", Catalog.summary(parts[1], ring, people))
        assertEquals("кому-нибудь · долго: Мама", Catalog.summary(parts[2], ring, people))
        // The person is no longer in the book.
        assertEquals("кому-нибудь · долго: человеку", Catalog.summary(parts[2], ring, emptyList()))
        val band = Demo.band()
        assertEquals("сердцебиение · 60%", Catalog.summary(band.about!!.shownParts[0], band, people))
        assertEquals("случайный цвет", Catalog.summary(band.about!!.shownParts[1], band, people))
    }

    @Test fun buttonTargets() {
        assertEquals(ButtonTarget.Anyone, ButtonTarget.of(json.parseToJsonElement("""{"anyone":true}""")))
        assertEquals(ButtonTarget.Person("7"), ButtonTarget.of(json.parseToJsonElement("""{"contact":"7"}""")))
        assertEquals(ButtonTarget.Nothing, ButtonTarget.of(JsonNull))
        assertEquals(ButtonTarget.Nothing, ButtonTarget.of(null))
        assertEquals(ButtonTarget.Nothing, ButtonTarget.of(json.parseToJsonElement("""{"anyone":false}""")))
        assertEquals("""{"contact":"7"}""", ButtonTarget.Person("7").json.toString())
        assertEquals("null", ButtonTarget.Nothing.json.toString())
    }

    @Test fun settingsMessageForAToy() {
        val band = Demo.band().copy(tz = "Europe/Lisbon", rev = "r7", name = "Band")
        val message = band.settingsMessage(Instant.parse("2026-07-01T10:00:00.250Z"))
        assertEquals("settings", message["type"].asText)
        assertEquals("r7", message["rev"].asText)
        assertEquals("Europe/Lisbon", message["tz"].asText)
        assertEquals(60, message["utc_offset"].asInt)
        assertEquals("2026-07-01T10:00:00Z", message["now"].asText)
        assertEquals(60, (message["values"] as JsonObject)["buzz"]!!.jsonObject["strength"].asInt)
    }

    @Test fun aMessageInChunks() {
        val text = """{"type":"settings","rev":"r1","name":"Браслет «Пульс»","values":{"buzz":{"on":true}}}""".toByteArray()
        // 20 bytes a write is what a link without a bigger MTU holds.
        val chunks = ToyFrames.split(text, 20)
        assertTrue(chunks.all { it.size <= 20 })
        assertTrue(chunks.dropLast(1).all { it[0] == 1.toByte() })
        assertEquals(0.toByte(), chunks.last()[0])
        val joiner = ToyFrames.Joiner()
        val got = chunks.mapNotNull { joiner.take(it) }
        assertEquals(1, got.size)
        assertEquals(String(text), String(got[0]))
        // One chunk when it fits, and an empty message is still a frame.
        assertEquals(1, ToyFrames.split("{}".toByteArray(), 244).size)
        assertEquals(listOf(0.toByte()), ToyFrames.split(ByteArray(0), 20).single().toList())
    }

    @Test fun aMessageTooLongIsDroppedWhole() {
        val joiner = ToyFrames.Joiner()
        val long = ByteArray(5000) { 'a'.code.toByte() }
        assertTrue(ToyFrames.split(long, 244).all { joiner.take(it) == null })
        // And the next one comes through.
        assertEquals("{}", String(joiner.take(byteArrayOf(0) + "{}".toByteArray())!!))
        // A link that dropped halfway leaves nothing behind.
        joiner.take(byteArrayOf(1) + "{\"half".toByteArray())
        joiner.reset()
        assertEquals("{}", String(joiner.take(byteArrayOf(0) + "{}".toByteArray())!!))
    }
}
