package app.control.net

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

// Cerminan daemon/src/protocol.ts

val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

const val CH_VIDEO: Byte = 1
const val CH_TERM: Byte = 2
const val CH_AUDIO: Byte = 3

@Serializable
data class Frame(
    val t: String,
    // res
    val id: Int = 0,
    val ok: Boolean = false,
    val data: JsonElement? = null,
    val error: String? = null,
    val code: String? = null,
    // ev, notify
    val s: String = "",
    val epoch: String = "",
    val seq: Int = 0,
    val e: Event? = null,
    val kind: String = "",
    val title: String = "",
    val body: String = "",
    // live
    val sessions: List<Live> = emptyList(),
    // screen, term
    val state: String = "",
    val message: String? = null,
    val look: Look? = null,
)

@Serializable
data class Shot(val id: String = "", val image: String? = null)

@Serializable
data class Look(val colors: Map<String, String>? = null, val wallpaper: String? = null)

@Serializable
data class Item(
    val id: String,
    val kind: String,
    val text: String = "",
    val name: String? = null,
    val title: String? = null,
    val status: String? = null,
    val output: String? = null,
)

@Serializable
data class Option(val label: String, val description: String = "")

@Serializable
data class Question(
    val question: String,
    val header: String = "",
    val multiSelect: Boolean = false,
    val options: List<Option> = emptyList(),
)

@Serializable
data class Perm(
    val id: String,
    val tool: String,
    val title: String = "",
    val body: String = "",
    val reason: String? = null,
    val always: String? = null,
    val questions: List<Question>? = null,
)

@Serializable
data class Meta(val state: String = "idle", val mode: String = "", val model: String = "", val title: String = "")

@Serializable
data class Event(
    val type: String,
    val item: Item? = null,
    val id: String = "",
    val kind: String = "",
    val text: String = "",
    val meta: Meta? = null,
    val perm: Perm? = null,
)

@Serializable
data class SeqEvent(val seq: Int, val e: Event)

@Serializable
data class Live(
    val id: String,
    val cwd: String = "",
    val state: String = "idle",
    val title: String = "",
    val pending: Int = 0,
    val finishedAt: Double = 0.0,
)

@Serializable
data class Hello(val name: String, val sessions: List<Live> = emptyList(), val token: String? = null, val look: Look? = null, val features: Set<String> = emptySet())

@Serializable
data class Snapshot(
    val id: String,
    val cwd: String,
    val epoch: String,
    val seq: Int,
    val meta: Meta,
    val items: List<Item> = emptyList(),
    val pending: List<Perm> = emptyList(),
)

@Serializable
data class OpenResult(val snapshot: Snapshot? = null, val events: List<SeqEvent>? = null)

@Serializable
data class Project(val name: String, val path: String)

@Serializable
data class SessionRow(
    val id: String,
    val title: String = "",
    val cwd: String = "",
    val modified: Double = 0.0,
    val external: String? = null,
    val state: String? = null,
)

@Serializable
data class Command(val name: String, val description: String = "")

@Serializable
data class Win(val address: String, val `class`: String, val title: String = "", val focused: Boolean = false)

@Serializable
data class Site(val name: String, val url: String = "")

@Serializable
data class Size(val width: Int, val height: Int)

@Serializable
data class Battery(val percent: Int, val discharging: Boolean)

@Serializable
data class Media(val playing: Boolean = false, val title: String = "", val artist: String = "", val position: Int = 0, val length: Int = 0, val seek: Boolean = false)

@Serializable
data class Status(
    val battery: Battery? = null,
    val volume: Int = 0,
    val muted: Boolean = false,
    val brightness: Int = 0,
    val locked: Boolean = false,
    val awake: Boolean = false,
    val standby: Boolean = false,
)
