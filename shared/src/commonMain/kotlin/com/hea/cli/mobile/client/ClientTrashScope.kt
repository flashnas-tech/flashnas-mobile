package com.hea.cli.mobile.client

/** Verified users.me role. Unknown and failed reads never become MEMBER. */
enum class ClientAccountRole { ADMIN, MEMBER }

/** UI-independent scope facts. None of these values grant system-trash or write permission. */
data class ClientAppTrashScope(
    val spaceId: String,
    val kind: ClientSpaceKind,
    val authorizedRoot: String,
)
data class ClientTrashScope(
    val source: ClientAuthorizedPath,
    val application: ClientAppTrashScope?,
    val initiallySystem: Boolean,
    val systemVisible: Boolean,
    val entryVisible: Boolean,
)

/** Callers bind retained navigation to their session/read source; this projection performs no IO. */
object ClientTrashScopes {
    /** Revalidate both the source and retained boundary without widening either grant.
     * null means the source cannot currently be established, not an empty trash listing.
     * A direct source can be known while its previous application scope is unavailable.
     */
    fun resolve(source: ClientAuthorizedPath, previousApplication: ClientAuthorizedPath?,
                catalog: ClientSpaceCatalog, role: ClientAccountRole): ClientTrashScope? {
        val current = validate(source, catalog) ?: return null
        val application = if(current.kind == ClientSpaceKind.DIRECT) {
            previousApplication?.takeUnless { it.kind == ClientSpaceKind.DIRECT }?.let { prior ->
                validate(prior.copy(path = prior.authorizedRoot), catalog)
            }
        } else current
        return ClientTrashScope(current, application?.let {
            ClientAppTrashScope(ServerContract.target(it.authorizedRoot).text("spaceId"), it.kind, it.authorizedRoot)
        }, current.kind == ClientSpaceKind.DIRECT && role == ClientAccountRole.ADMIN,
            systemVisible = role == ClientAccountRole.ADMIN,
            entryVisible = role == ClientAccountRole.ADMIN || application != null)
    }

    /** Remember only an accepted application boundary; direct navigation leaves it unchanged. */
    fun rememberApplication(accepted: ClientAuthorizedPath, previous: ClientAuthorizedPath?): ClientAuthorizedPath? =
        if(accepted.kind == ClientSpaceKind.DIRECT) previous else accepted.copy(path = accepted.authorizedRoot)

    private fun validate(value: ClientAuthorizedPath, catalog: ClientSpaceCatalog): ClientAuthorizedPath? =
        SpacePaths.navigationPath(value.path, value.authorizedRoot, catalog)?.takeIf { it.kind == value.kind }
}
