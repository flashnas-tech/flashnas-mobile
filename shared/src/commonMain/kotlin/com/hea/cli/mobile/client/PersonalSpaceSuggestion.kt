package com.hea.cli.mobile.client

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A hint for the authenticated user's create form. It never grants access to a path. */
sealed interface PersonalSpaceSuggestion {
    data class Reserved(val parentRoot: String, val directoryName: String) : PersonalSpaceSuggestion
    data object NotReserved : PersonalSpaceSuggestion
    data object Unknown : PersonalSpaceSuggestion
}

private fun singleName(value: String) = value.isNotBlank() && value != "." && value != ".." &&
    value.none { it == '/' || it == '\\' || it.isISOControl() }

internal fun decodePersonalSpaceSuggestion(result: JsonObject): PersonalSpaceSuggestion {
    val unknown = PersonalSpaceSuggestion.Unknown
    val hint = result["personalSpaceSuggestion"] as? JsonObject ?: return unknown
    if (hint == fields("status" to "notReserved")) return PersonalSpaceSuggestion.NotReserved
    if (hint["status"] != JsonPrimitive("reserved")) return unknown
    fun string(key: String) = (hint[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val parent = string("parentRoot") ?: return unknown
    val name = string("directoryName") ?: return unknown
    // An invalid hint must never become an editable but apparently approved default.
    val path = SpacePaths.nativeDisplay(parent)
    val absolute = when {
        path.startsWith('/') -> '\\' !in path && "//" !in path
        '/' in path -> false
        path.startsWith("\\\\") -> !path.startsWith("\\\\?\\") &&
            path.drop(2).split('\\').take(2).let { it.size == 2 && it.all(::singleName) }
        else -> path.length >= 3 && (path[0] in 'A'..'Z' || path[0] in 'a'..'z') && path[1] == ':' && path[2] == '\\'
    }
    if (!absolute || path.any { it.isISOControl() } || path.split('/', '\\').any { it == "." || it == ".." } ||
        !singleName(name)) return unknown
    return PersonalSpaceSuggestion.Reserved(parent, name)
}

/** Use the native parent and name separately on the wire. Only the preview joins them. */
data class PersonalSetupLocation(val parent: String, val name: String, val existing: Boolean = false) {
    val preview: String get() {
        val root = SpacePaths.nativeDisplay(parent)
        if (existing || root.isBlank() || name.isBlank()) return root
        val separator = if (root.startsWith('/')) "/" else "\\"
        return if (root.endsWith(separator)) root + name else root + separator + name
    }
    val complete: Boolean get() = parent.isNotBlank() && (existing || singleName(name))

    fun select(path: String, reserved: PersonalSpaceSuggestion.Reserved?): PersonalSetupLocation {
        // A reserved leaf is already the destination, never a parent for a second copy of the name.
        if (!existing && reserved != null && SpacePaths.nativeDisplay(path).trimEnd('/', '\\') == reserved.location.preview)
            return reserved.location
        return copy(parent = path)
    }
}

private val PersonalSpaceSuggestion.Reserved.location: PersonalSetupLocation
    get() = PersonalSetupLocation(parentRoot, directoryName)

data class PersonalSetupStatus(val target: PersonalSetupLocation, val refreshOnly: Boolean, val canReselect: Boolean)

/** Only the operator's edits are saved. A reservation is always obtained again for a new session. */
class PersonalSetupFormState(defaultName: String, edited: PersonalSetupLocation?,
    suggestion: PersonalSpaceSuggestion?, pending: PersonalSetupStatus?) {
    val editable = pending == null || pending.canReselect
    val refreshOnly = pending?.refreshOnly == true
    val hint = suggestion.takeIf { edited == null && pending == null }
    val location = edited?.takeIf { editable } ?: pending?.target ?:
        (hint as? PersonalSpaceSuggestion.Reserved)?.location ?: PersonalSetupLocation("", defaultName)
    val reselect = pending?.canReselect == true && pending.target == location
    val canContinue = refreshOnly || (!reselect && location.complete)
}

/** Only for an already validated JSON-RPC envelope for this request. */
internal fun allowsPersonalSpaceReselection(method: String, envelope: JsonObject): Boolean {
    if (method != ServerContract.CONFIGURE_PERSONAL_SPACE) return false
    val error = envelope["error"] as? JsonObject ?: return false
    val data = error["data"] as? JsonObject ?: return false
    return error["code"] == JsonPrimitive(1002) && data["code"] == JsonPrimitive("PERMISSION_DENIED") &&
        data["canReselectPersonalSpace"] == JsonPrimitive(true) && "reason" !in data
}

/** A rejection is only one half of the proof. The receipt still needs a fresh, matching context. */
internal class PersonalSpaceWriteRefused : Exception()
