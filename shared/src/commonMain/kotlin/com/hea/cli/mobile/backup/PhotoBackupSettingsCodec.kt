package com.hea.cli.mobile.backup
import kotlinx.serialization.json.*

/** The native adapters persist the same settings contract; account and profile select the store. */
object PhotoBackupSettingsCodec {
    fun encode(value: PhotoBackupSettings): String = buildJsonObject {
        put("albums",JsonArray(value.albums.sorted().map(::JsonPrimitive)))
        put("wifiOnly",value.wifiOnly);put("automatic",value.automatic);put("chargingOnly",value.chargingOnly)
    }.toString()
    fun decode(value: String): PhotoBackupSettings {
        val row=Json.parseToJsonElement(value).jsonObject
        return PhotoBackupSettings(row.getValue("albums").jsonArray.map {it.jsonPrimitive.content.also {id->require(id.isNotBlank())}}.toSet(),
            row.getValue("wifiOnly").jsonPrimitive.boolean,row.getValue("automatic").jsonPrimitive.boolean,row.getValue("chargingOnly").jsonPrimitive.boolean)
    }
}
