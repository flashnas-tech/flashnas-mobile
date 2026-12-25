package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.protocol.common.UserIdentity
import kotlin.test.*

class ComputerAccountRowsTest {
    private fun account(device: String, id: String, username: String = "innost") =
        AccountRecord(AccountScope(ServerIdentity(device), id), UserIdentity(id, username))
    private fun computer(name: String, vararg accounts: AccountRecord) =
        KnownComputer(ServerRecord(accounts[0].scope.server, null, name), accounts.toList())

    @Test fun oneAccountUsesComputerNameWithoutDuplicatingUsername() {
        val a = account("nas-a", "a")
        val row = computerAccountRows(listOf(computer("Office", a)), emptyMap(), a.scope, "神农", "").single()
        assertEquals("Office", row.name); assertNull(row.subtitle); assertTrue(row.selected); assertEquals(a, row.account)
    }
    @Test fun sameComputerAccountsRemainDistinctEvenAfterFiltering() {
        val a = account("nas-a", "a"); val b = account("nas-a", "b", "guest")
        val rows = computerAccountRows(listOf(computer("Office", a, b)), mapOf(b.scope to ClientAccountPresentation("访客")), a.scope, "神农", "")
        assertEquals(listOf("神农 · innost", "访客 · guest"), rows.map { it.subtitle })
        assertEquals(listOf(true, false), rows.map { it.selected })
        val filtered = computerAccountRows(listOf(computer("Office", a, b)), mapOf(b.scope to ClientAccountPresentation("访客")), a.scope, "神农", " 访客 ").single()
        assertEquals(b, filtered.account); assertEquals("访客 · guest", filtered.subtitle)
    }
    @Test fun sameUsernameOnDifferentComputersNeverSharesSelectionOrNickname() {
        val a = account("nas-a", "u"); val b = account("nas-b", "u")
        val computers = listOf(computer("Office", a), computer("Home", b))
        val rows = computerAccountRows(computers, mapOf(b.scope to ClientAccountPresentation("另一人")), a.scope, "神农", " INNOST ")
        assertEquals(2, rows.size); assertEquals(listOf(true,false), rows.map { it.selected })
        assertEquals(b, computerAccountRows(computers,mapOf(b.scope to ClientAccountPresentation("另一人")),a.scope,"神农","另一人").single().account)
    }
    @Test fun blankNicknameFallsBackAndSearchUsesFullLongName() {
        val a = account("nas", "a"); val b = account("nas", "b", "guest")
        val name = "A very long computer name with a unique suffix"
        val rows = computerAccountRows(listOf(computer(name,a,b)),mapOf(b.scope to ClientAccountPresentation("guest")),a.scope,"  "," UNIQUE SUFFIX ")
        assertEquals(listOf("innost","guest"),rows.map { it.subtitle })
        assertTrue(computerAccountRows(listOf(computer(name,a,b)),emptyMap(),a.scope,null,"absent").isEmpty())
    }

    @Test fun serviceAndDeviceNamesShareOneLabelAndBothAreSearchable() {
        val a = account("nas-a", "a"); val b = account("nas-a", "b", "guest")
        val computer = KnownComputer(ServerRecord(a.scope.server, " macm3 ", " fanpingDeng 的 Mac "), listOf(a,b))
        for (query in listOf("", "MACM3", "fanpingDeng", "guest")) {
            val rows = computerAccountRows(listOf(computer), emptyMap(), a.scope, null, query)
            assertEquals(if(query == "guest") 1 else 2, rows.size)
            rows.forEach { assertEquals("macm3（fanpingDeng 的 Mac）", it.name); assertEquals("macm3", it.serviceName); assertEquals("fanpingDeng 的 Mac", it.deviceName) }
        }
        val renamed = computer.copy(server=computer.server.copy(accessName="home"))
        assertEquals(a,computerAccountRows(listOf(renamed),emptyMap(),a.scope,null,"").first().account)
    }
    @Test fun usernamesDetermineAmbiguityOnOneComputerBeforeSearch() {
        val first = account("nas-a", "1875", "em")
        val second = account("nas-a", "4281", "em")
        val guest = account("nas-a", "5783", "guest")
        val other = account("nas-b", "1875", "em")
        val computers = listOf(computer("Desk", first, first, guest), computer("Desk", second), computer("Desk", other))
        val presentations = mapOf(first.scope to ClientAccountPresentation("Alex"),
            second.scope to ClientAccountPresentation("Bailey"), guest.scope to ClientAccountPresentation("Alex"))
        fun rows(q: String = "", current: AccountScope? = first.scope) =
            computerAccountRows(computers, presentations, current, null, q)
        assertEquals(listOf("1875", null, "4281", null), rows().map { it.accountNumber })
        assertEquals("4281", rows("Bailey").single().accountNumber)
        assertEquals(second, rows("4281").single().account)
        assertEquals(first, rows("#1875").single().account)
        assertEquals(first, rows().single { it.selected }.account)
        assertEquals(other, rows(current = other.scope).single { it.selected }.account)
        assertFalse(rows(current = null).any { it.selected })
        assertNull(first.disambiguatingNumber(listOf(first, first, other)))
    }
    @Test fun absentBlankOrIdenticalNamesDoNotProduceEmptyParentheses() {
        val a=account("nas-a","a")
        for ((service,device,expected) in listOf(
            Triple(null,"Mac","Mac"), Triple("  ","Mac","Mac"), Triple("macm3",null,"macm3"),
            Triple(" macm3 ","macm3","macm3"), Triple(null,"  ","nas-a"))) {
            val row=computerAccountRows(listOf(KnownComputer(ServerRecord(a.scope.server,service,device),listOf(a))),emptyMap(),a.scope,null,"").single()
            assertEquals(expected,row.name); assertTrue(row.selected)
        }
    }
}
