package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlin.test.*

class ClientTrashScopeTest {
    private val personal = ClientSpaceDescriptor("sp_owner", "Same", ClientSpaceKind.PERSONAL, true, listOf(""))
    private val sharedSpace = ClientSpaceDescriptor("sp_public", "Same", ClientSpaceKind.PUBLIC, false, listOf("Team"))
    private val direct = ClientSpaceDescriptor("sp_host_d", "Same", ClientSpaceKind.DIRECT, true, listOf("Work"))
    private val catalog = ClientSpaceCatalog(listOf(personal, sharedSpace, direct))
    private fun target(path: String) = assertNotNull(SpacePaths.authorizedPath(path, catalog))

    @Test fun applicationEntryResetsSystemAndDirectPreservesActualPreviousSpace() {
        val mine = target("/spaces/sp_owner/files/one")
        val shared = target("/spaces/sp_public/files/Team/two")
        val disk = target("/spaces/sp_host_d/files/Work/three")
        for(source in listOf(mine, shared)) {
            val entry = assertNotNull(ClientTrashScopes.resolve(source, disk, catalog, ClientAccountRole.ADMIN))
            assertFalse(entry.initiallySystem)
            assertEquals(source.kind, entry.application?.kind)
            assertEquals(source.authorizedRoot, entry.application?.authorizedRoot)
        }
        val remembered = ClientTrashScopes.rememberApplication(shared, mine)
        assertEquals(shared.authorizedRoot, remembered?.path)
        assertEquals(remembered, ClientTrashScopes.rememberApplication(disk, remembered))
        val entry = assertNotNull(ClientTrashScopes.resolve(disk, remembered, catalog, ClientAccountRole.ADMIN))
        assertTrue(entry.initiallySystem)
        assertEquals("sp_public", entry.application?.spaceId)
        assertEquals(ClientSpaceKind.PUBLIC, entry.application?.kind)
        assertEquals("/spaces/sp_public/files/Team", entry.application?.authorizedRoot)
        assertEquals(disk, entry.source)
    }
    @Test fun revalidationNeverGuessesAnApplicationScopeOrWidensRetainedBoundary() {
        val disk = target("/spaces/sp_host_d/files/Work/three")
        val shared = target("/spaces/sp_public/files/Team/two")
        val narrow = shared.copy(authorizedRoot = shared.path)
        val entry = assertNotNull(ClientTrashScopes.resolve(disk, narrow, catalog, ClientAccountRole.ADMIN))
        assertEquals(narrow.authorizedRoot, entry.application?.authorizedRoot)
        for(prior in listOf(null, disk)) {
            val directOnly = assertNotNull(ClientTrashScopes.resolve(disk, prior, catalog, ClientAccountRole.ADMIN))
            assertTrue(directOnly.initiallySystem)
            assertEquals(disk, directOnly.source)
            assertNull(directOnly.application)
        }
        val revoked = ClientSpaceCatalog(listOf(personal, sharedSpace.copy(roots = emptyList()), direct))
        assertNull(assertNotNull(ClientTrashScopes.resolve(disk, shared, revoked, ClientAccountRole.ADMIN)).application)
        val changedKind = ClientSpaceCatalog(listOf(personal, sharedSpace.copy(kind = ClientSpaceKind.DIRECT), direct))
        assertNull(assertNotNull(ClientTrashScopes.resolve(disk, shared, changedKind, ClientAccountRole.ADMIN)).application)
        val narrowerGrant = ClientSpaceCatalog(listOf(personal, sharedSpace.copy(roots = listOf("Team/other")), direct))
        assertNull(assertNotNull(ClientTrashScopes.resolve(disk, shared, narrowerGrant, ClientAccountRole.ADMIN)).application)
    }
    @Test fun memberSeesOnlyValidatedApplicationAndRoleChangeRetiresSystemSelection() {
        val mine = target("/spaces/sp_owner/files/one")
        val disk = target("/spaces/sp_host_d/files/Work/three")
        for (source in listOf(mine, disk)) {
            val member = assertNotNull(ClientTrashScopes.resolve(source, mine, catalog, ClientAccountRole.MEMBER))
            assertFalse(member.systemVisible); assertFalse(member.initiallySystem); assertTrue(member.entryVisible)
            assertEquals("sp_owner", member.application?.spaceId)
        }
        val hidden = assertNotNull(ClientTrashScopes.resolve(disk, null, catalog, ClientAccountRole.MEMBER))
        assertFalse(hidden.entryVisible); assertFalse(hidden.systemVisible); assertFalse(hidden.initiallySystem)
        val admin = assertNotNull(ClientTrashScopes.resolve(disk, null, catalog, ClientAccountRole.ADMIN))
        assertTrue(admin.entryVisible); assertTrue(admin.systemVisible); assertTrue(admin.initiallySystem)
        val revoked = ClientSpaceCatalog(listOf(direct))
        assertFalse(assertNotNull(ClientTrashScopes.resolve(disk, mine, revoked, ClientAccountRole.MEMBER)).entryVisible)
    }
    @Test fun unknownOrRevokedSourceHasNoProjectionAndNoFallback() {
        val disk = target("/spaces/sp_host_d/files/Work/three")
        val shared = target("/spaces/sp_public/files/Team/two")
        for(spaces in listOf(emptyList(), listOf(personal, sharedSpace),
            listOf(personal, sharedSpace, direct.copy(kind = null)),
            listOf(personal, sharedSpace, direct.copy(roots = emptyList())))) {
            assertNull(ClientTrashScopes.resolve(disk, shared, ClientSpaceCatalog(spaces), ClientAccountRole.ADMIN))
        }
        assertNull(ClientTrashScopes.resolve(disk.copy(path = "/spaces/sp_host_d/files/elsewhere"), shared, catalog, ClientAccountRole.ADMIN))
        assertNull(ClientTrashScopes.resolve(disk.copy(kind = ClientSpaceKind.PERSONAL), shared, catalog, ClientAccountRole.ADMIN))
    }
}
