package io.github.matztam.multibmsmonitor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

class Battery(
    val address: String, val serial: String, val type: BmsType, name: String, val connection: BmsConnection,
) {
    var name by mutableStateOf(name)
}

/** Batteries that belong together, such as those of a boat, camper or house. Only the batteries of the current profile are connected. */
class Profile(name: String) {
    var name by mutableStateOf(name)
    val batteries = mutableStateListOf<Battery>()
}

/**
 * Which profile to show, given how many batteries of each are in reach. The [current] one stays as
 * long as any of its batteries is there, so two boats side by side do not cause jumping.
 */
fun chooseProfile(current: Int, inReach: List<Int>): Int = when {
    inReach.getOrElse(current) { 0 } > 0 -> current
    inReach.all { it == 0 } -> current
    else -> inReach.indices.maxBy { inReach[it] }
}

data class SavedBattery(val address: String, val serial: String, val type: BmsType, val name: String)
data class SavedProfile(val name: String, val batteries: List<SavedBattery>)

/** Storage format. Version 1.2 and older kept a single list without profiles and only knew JK. */
object Storage {
    fun read(profiles: String?, oldList: String?, defaultName: String): List<SavedProfile> = when {
        profiles != null -> JSONArray(profiles).objects().map {
            SavedProfile(it.getString("name"), batteries(it.getJSONArray("batteries")))
        }
        oldList != null -> listOf(SavedProfile(defaultName, batteries(JSONArray(oldList))))
        else -> emptyList()
    }

    fun write(profiles: List<SavedProfile>): String = JSONArray().also { list ->
        profiles.forEach { p ->
            val batteries = JSONArray()
            p.batteries.forEach {
                batteries.put(
                    JSONObject().put("address", it.address).put("serial", it.serial)
                        .put("type", it.type.name).put("name", it.name),
                )
            }
            list.put(JSONObject().put("name", p.name).put("batteries", batteries))
        }
    }.toString()

    private fun batteries(a: JSONArray) = a.objects().map {
        val type = BmsType.entries.firstOrNull { t -> t.name == it.optString("type") } ?: BmsType.JK
        SavedBattery(it.getString("address"), it.getString("serial"), type, it.getString("name"))
    }

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
}
