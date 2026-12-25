package com.hea.cli

import com.hea.cli.mobile.task.*
import kotlin.test.*

class TaskNotificationRouteTest {
    private val target = requireNotNull(TaskNotificationRoute.encode("server", "user"))
    private fun decide(device: String?="server", user: String?="user", settled:Boolean=true, allowed:Boolean=true)=
        TaskNotificationRoute.decide(target,device,user,settled,allowed)
    @Test fun waitsForRestoreEvenWithOldAccountStillVisible() {
        assertEquals(TaskNotificationDecision.WAIT,decide(settled=false))
        assertEquals(TaskNotificationDecision.WAIT,decide(device="old",settled=false))
        assertEquals(TaskNotificationDecision.WAIT,decide(device=null,user=null,settled=false))
    }
    @Test fun opensOnlyMatchingAuthorizedAccount() {
        assertEquals(TaskNotificationDecision.OPEN_TASKS,decide())
        assertEquals(TaskNotificationDecision.SELECT_ACCOUNT,decide(device="other"))
        assertEquals(TaskNotificationDecision.SELECT_ACCOUNT,decide(user="other"))
        assertEquals(TaskNotificationDecision.SELECT_ACCOUNT,decide(device=null,user=null))
        assertEquals(TaskNotificationDecision.SELECT_ACCOUNT,decide(allowed=false))
    }
    @Test fun delimitersAndUnicodeCannotCollide() {
        val a=requireNotNull(TaskNotificationRoute.encode("server:other","用户"))
        val b=requireNotNull(TaskNotificationRoute.encode("server","other:用户"))
        assertNotEquals(a,b)
        assertEquals(TaskNotificationDecision.SELECT_ACCOUNT,TaskNotificationRoute.decide(a,"server","other:用户",true,true))
        assertEquals(TaskNotificationDecision.OPEN_TASKS,TaskNotificationRoute.decide(a,"server:other","用户",true,true))
    }
    @Test fun rejectsMalformedLegacyAndOversizedTargetsBeforeRestore() {
        for(value in listOf("server:user","null","[]","{}",target.replace("\"version\":1","\"version\":2"),
            target.replace("\"version\":1","\"version\":\"1\""),target.replace("\"userId\":\"user\"","\"userId\":123"),
            target.dropLast(1)+",\"url\":\"http://example.test\"}","x".repeat(2049))) {
            assertEquals(TaskNotificationDecision.REJECT,TaskNotificationRoute.decide(value,"server","user",false,true))
        }
        assertNull(TaskNotificationRoute.encode("", "user"))
        assertNull(TaskNotificationRoute.encode("server", "\u0000user"))
    }
}
