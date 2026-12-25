package com.hea.cli.mobile.client
import kotlin.test.*
import com.hea.cli.mobile.task.*
import com.hea.cli.common.scope.*
import com.hea.cli.protocol.common.RemotePath
import com.hea.cli.fs.ContentRef
import com.hea.cli.protocol.filecenter.*
class ClientTaskPresentationTest {
    @Test fun nonterminalTasksRemainInProgress() {
        for(state in listOf("QUEUED","RUNNING","PAUSED","WAITING_NETWORK","WAITING_AUTHENTICATION","RETRY_SCHEDULED","active","paused")) assertTrue(ClientTaskPresentation.matches(state,"active"))
        for(state in listOf("SUCCEEDED","finished","FAILED","CANCELLED")) assertFalse(ClientTaskPresentation.matches(state,"active"))
        assertTrue(ClientTaskPresentation.matches("SUCCEEDED","finished"))
        assertFalse(ClientTaskPresentation.matches("PAUSED","finished"))
    }
    @Test fun terminalRowsNeverOfferEmptyOrInvalidControls() {
        for(state in listOf("SUCCEEDED","finished","CANCELLED")) assertTrue(ClientTaskPresentation.actions(state).isEmpty())
        assertEquals(listOf("retry","cancel"),ClientTaskPresentation.actions("FAILED"))
        assertEquals(listOf("resume","cancel"),ClientTaskPresentation.actions("PAUSED"))
        assertEquals(listOf("pause","cancel"),ClientTaskPresentation.actions("RUNNING"))
        assertFalse("retry" in ClientTaskPresentation.actions("RECONCILIATION_REQUIRED"))
    }
    @Test fun completedSizeIsNotShownTwiceAndUnknownSizeIsNotZero() {
        assertEquals(ClientStorageCapacity.format(62),ClientTaskPresentation.amount("SUCCEEDED",62,62))
        assertEquals(ClientStorageCapacity.format(62),ClientTaskPresentation.amount("finished",62,null))
        assertNull(ClientTaskPresentation.amount("RUNNING",null,null))
        assertTrue(ClientTaskPresentation.amount("RUNNING",62,null)!!.endsWith(" / —"))
        assertEquals(ClientTaskPresentation.amount("finished",62,null), ClientTaskPresentation.amount("RUNNING",62,null,archive=true))
    }
    @Test fun kindFilteringPrecedesPagingAndBulkIgnoresVisibleFilter() {
        val scope=AccountScope(ServerIdentity("r45"),"alice")
        fun row(id:Int, payload:TaskPayload, state:TaskState)=TaskRecord(TaskRef(scope,id.toString()),TaskRequest(scope,payload,id.toString()),state,0)
        val download=TaskPayload.Download(DownloadRequest(DownloadSource.File(RemotePath("sp_alice/one.jpg"))),null,null)
        val rows=(1..35).map {row(it,download,TaskState.SUCCEEDED)} + row(36,TaskPayload.Upload(ContentRef("content://media/external/file/1"),RemotePath("sp_alice"),"one.jpg"),TaskState.PAUSED)
        assertEquals("36",ClientTaskPresentation.filtered(rows,"upload","all").take(30).single().ref.id)
        assertTrue(ClientTaskPresentation.filtered(rows,"upload","finished").isEmpty())
        assertEquals(setOf("resume","cancel"),ClientTaskPresentation.bulkActions(rows))
        assertTrue(ClientTaskPresentation.bulkActions(rows.take(35)).isEmpty())
    }
}
