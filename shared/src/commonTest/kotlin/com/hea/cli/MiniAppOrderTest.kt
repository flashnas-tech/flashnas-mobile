package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.mobile.miniapp.MiniAppOrder
import kotlin.test.*

class MiniAppOrderTest {
    private val alice = AccountScope(ServerIdentity("nas-a"), "alice")

    @Test fun defaultPlacesSyncAfterAccess() {
        assertEquals(listOf("access", "sync", "download", "nvr", "network", "management"), MiniAppOrder.visible(emptyList()))
    }

    @Test fun newFeatureAppendsWithoutRearrangingCustomOrder() {
        val old = listOf("nvr", "access", "download", "network", "management")
        assertEquals(old + "sync", MiniAppOrder.visible(old))
    }

    @Test fun hiddenSlotsSurviveEditingAndReturnInPlace() {
        val saved = listOf("access", "future", "nvr", "sync", "download", "network", "management")
        val edited = MiniAppOrder.visible(saved).reversed()
        val merged = MiniAppOrder.merge(saved, edited)
        assertEquals("future", merged[1])
        assertEquals(edited, MiniAppOrder.visible(merged))
        assertEquals(merged, MiniAppOrder.visible(merged, MiniAppOrder.defaults + "future"))
    }

    @Test fun onlyCompleteUniqueListsCanBeSaved() {
        assertFailsWith<IllegalArgumentException> { MiniAppOrder.merge(emptyList(), listOf("access")) }
        assertFailsWith<IllegalArgumentException> { MiniAppOrder.merge(emptyList(), MiniAppOrder.defaults + "access") }
        assertFailsWith<IllegalArgumentException> { MiniAppOrder.merge(emptyList(), MiniAppOrder.defaults + "unexpected") }
    }

    @Test fun reopeningRequiresBothStableIdentities() {
        val order = MiniAppOrder.defaults.reversed()
        val text = MiniAppOrder.encode(order, alice)
        assertEquals(order, MiniAppOrder.decode(text, alice))
        assertEquals(emptyList(), MiniAppOrder.decode(text, AccountScope(alice.server, "bob")))
        assertEquals(emptyList(), MiniAppOrder.decode(text, AccountScope(ServerIdentity("nas-b"), "alice")))
        // Display name, IP, release/package IDs and main/test are deliberately absent.
        assertEquals(setOf("schema", "deviceId", "userId", "ids"),
            kotlinx.serialization.json.Json.parseToJsonElement(text).let { it as kotlinx.serialization.json.JsonObject }.keys)
    }

    @Test fun corruptAndDuplicateRecordsRecoverWithoutInventingIds() {
        assertEquals(emptyList(), MiniAppOrder.decode("{", alice))
        assertEquals(emptyList(), MiniAppOrder.decode("x".repeat(65537), alice))
        assertEquals(emptyList(), MiniAppOrder.decode(MiniAppOrder.encode(listOf("../access"), alice), alice))
        assertEquals(listOf("sync", "access"), MiniAppOrder.decode(MiniAppOrder.encode(listOf("sync", "sync", "access"), alice), alice))
    }

    @Test fun movesUseStableIdsAndBounds() {
        val original = MiniAppOrder.defaults
        assertEquals(listOf("sync", "access") + original.drop(2), MiniAppOrder.move(original, "sync", 0))
        assertEquals(original, MiniAppOrder.move(original, "access", -1))
        assertEquals(original, MiniAppOrder.move(original, "management", original.size))
        assertEquals(original, MiniAppOrder.move(original, "absent", 0))
    }
}
