package com.hea.cli
import com.hea.cli.mobile.client.*
import kotlinx.serialization.json.*
import kotlin.test.*
class FeedbackDiagnosticsTest {
 @Test fun backupFieldsRequireClosedNamesEventsAndValues() {
  fun project(event: String) = feedbackLogRecord("""{"event":"$event","fields":{"albumPages":"1","verifyBatches":"2","verifyItems":"199","memberPages":"paths","indexHits":"-1","planHits":"1","waitMs":"300","slowestMs":"1.23","photoStatus":"VERIFYING","profile":"private","path":"private","token":"private"}}""")!!.obj("fields")
  assertEquals(setOf("albumPages","planHits","waitMs","verifyBatches","verifyItems"), project("backup.photo.lookup").keys)
  assertEquals(setOf("photoStatus"), project("backup.photo.status").keys)
  assertEquals(setOf("photoStatus"), project("notification.submitted").keys)
  assertTrue(project("unrelated").isEmpty())
  assertTrue(feedbackLogRecord("""{"event":"backup.photo.status","fields":{"photoStatus":"private"}}""")!!.obj("fields").isEmpty())
 }
 @Test fun windowGeometrySurvivesOnlyTheClosedWindowProjection() {
  fun project(event: String = "window.layout", component: String = "mobile.window") =
   feedbackLogRecord("""{"component":"$component","event":"$event","fields":{
       "layoutTrigger":"created","windowWidth":"1820","safeWidthDp":"805","paneLeft":"932",
       "navigation":"wide","foldReported":"true","foldCount":"1","fold0Axis":"vertical",
       "fold0Posture":"half","fold0Separating":"true","fold0Occluded":"false","fold0Left":"910",
       "appLanguage":"en-US","densityDpi":"360","fontPercent":"100","orientation":"portrait",
       "surface":"private","fold1Left":"-1","fold2Top":"4","paneTop":"99999999","paneRight":"003",
       "requestId":"unrelated","address":"example.invalid","file":"private","deviceName":"private"
   }}""")!!.obj("fields")
  assertEquals(setOf("layoutTrigger","windowWidth","safeWidthDp","paneLeft","navigation","foldReported",
    "foldCount","fold0Axis","fold0Posture","fold0Separating","fold0Occluded","fold0Left","appLanguage",
    "densityDpi","fontPercent","orientation"), project().keys)
  assertTrue(project(component="mobile.connection").isEmpty())
  assertTrue(project(event="other.event").isEmpty())
  assertTrue(com.hea.cli.common.logging.isLifecycleDiagnostic("window.layout"))
 }

 @Test fun indicatorProjectionRequiresTheRightEventAndClosedValues() {
  fun details(event: String = "indicator.displayed", component: String = "mobile.connection",
              icon: String = "checking", path: String = "UNKNOWN", transport: String = "NONE") =
   feedbackLogRecord("""{"component":"$component","event":"$event","fields":{"indicator":"$icon","connectionPath":"$path","networkTransport":"$transport","generation":"secret","ssid":"private","address":"example.invalid","scope":"alice"}}""")!!.obj("fields")
  for (icon in listOf("offline", "checking", "unconfirmed", "direct", "relay")) {
   val sample = details(icon = icon)
   assertEquals(setOf("indicator","connectionPath","networkTransport"),sample.keys)
   assertEquals(icon,sample.text("indicator"))
  }
  assertTrue(details(component = "mobile.other").isEmpty())
  assertTrue(details(event = "other.event").isEmpty())
  assertTrue(details(icon = "alice", path = "example.invalid", transport = "private").isEmpty())
  assertEquals("DIRECT",details(path = "DIRECT",transport = "WIFI").text("connectionPath"))
 }

 @Test fun tailcatPathAndNetworkFamiliesSurviveButAddressesDoNot() {
  for(path in listOf("UNKNOWN","DIRECT_IPV4","DIRECT_IPV6","RELAY")) {
   val row=feedbackLogRecord("""{"event":"connection.tailcat_path","fields":{"tailcatPath":"$path","transport":"CELLULAR","ipv4Available":"true","ipv6Available":"true","path":"/private/photo","endpoint":"[2001:db8::1]:123","token":"secret"}}""")!!
   val f=row.obj("fields")
   assertEquals(4,f.size); assertEquals(path,f.text("tailcatPath"))
   assertFalse(row.toString().contains("secret")); assertFalse(f.containsKey("path")); assertFalse(f.containsKey("endpoint"))
  }
  val invalid=feedbackLogRecord("""{"event":"connection.tailcat_path","fields":{"tailcatPath":"secret","ipv6Available":"2001:db8::1"}}""")!!
  assertTrue(invalid.obj("fields").isEmpty())
 }

 @Test fun lifecycleSurvivesBackupFloodWithFailureChainAndNoDuplicates() {
  fun row(n:Int,event:String,level:String="INFO",data:JsonObject=fields())=fields(
    "timestamp" to n.toString().padStart(8,'0'), "event" to event,"level" to level,"fields" to data).toString()
  val lifecycle=listOf(row(0,"restore.identity_loaded"),row(1,"restore.completed",data=fields("state" to "CACHED")),
    row(2,"miniapp.directory.completed",data=fields("count" to "7")))
  val failed=listOf(row(3,"backup.scan.started",data=fields("scanId" to "s1")),
    row(4,"backup.scan.task_registered",data=fields("scanId" to "s1","taskId" to "t1")),
    row(5,"transfer.upload.failed","WARN",fields("taskId" to "t1","stage" to "mapping")))
  val noise=(6..10005).map { row(it,"task.enqueued",data=fields("taskId" to "noise-$it")) }
  val exported=feedbackDiagnosticRecords(lifecycle+failed+noise+lifecycle,8192)
  for(event in listOf("restore.identity_loaded","restore.completed","miniapp.directory.completed","backup.scan.started","backup.scan.task_registered","transfer.upload.failed"))
    assertEquals(1,exported.count { it.text("event")==event },event)
  assertEquals("CACHED",exported.first {it.text("event")=="restore.completed"}.obj("fields").text("state"))
  assertTrue(JsonArray(exported).toString().encodeToByteArray().size<=8192)
  assertEquals(exported.sortedBy {it.text("timestamp")},exported)
 }
 @Test fun miniScriptLocationSurvivesButExternalUrlsAndMessagesDoNot() {
  val safe=feedbackLogRecord("""{"event":"miniapp.script_failed","fields":{"asset":"shared/bridge.js","line":"42","code":"javascript_error","message":"secret body","url":"https://private/?token=secret"}}""")!!.obj("fields")
  assertEquals("shared/bridge.js",safe.text("asset"));assertEquals("42",safe.text("line"))
  assertFalse(safe.toString().contains("secret"));assertFalse(safe.containsKey("url"))
  for(asset in listOf("https://private/secret.js","../secret.js","/private/secret.js")) {
   val row=feedbackLogRecord(buildJsonObject {put("event","miniapp.script_failed");put("fields",buildJsonObject {put("asset",asset);put("line","-1")})}.toString())!!.obj("fields")
   assertFalse(row.containsKey("asset"));assertFalse(row.containsKey("line"))
  }
 }
 @Test fun controlledTaskAndRefreshFieldsSurviveWithoutSecrets() {
  val row=feedbackLogRecord("""{"event":"task.storage_write_failed","fields":{"taskId":"abc-123","type":"SQLiteDatabaseLockedException","state":"RETRY_SCHEDULED","completedBytes":"1024","expectedRevision":"8","retries":"2","retrying":"true","transport":"WIFI","internet":"true","code":"content_invalidated","token":"secret","path":"/private/photo.jpg","message":"private exception"}}""")!!
  val f=row.obj("fields");assertEquals(10,f.size);assertEquals("2",f.text("retries"));assertEquals("SQLiteDatabaseLockedException",f.text("type"))
  assertFalse(row.toString().contains("secret"));assertFalse(row.toString().contains("private"))
 }
 @Test fun failuresHaveReservedBudgetAndEventsAreChronological() {
  val lines=(0..300).map {n->"""{"timestamp":"2026-11-05T03:${n.toString().padStart(3,'0')}","level":"${if(n==1) "ERROR" else "INFO"}","event":"${if(n==1) "content.refresh_failed" else "network.changed"}","fields":{"code":"content_invalidated"}}"""}
  val rows=feedbackDiagnosticRecords(lines.reversed(),2048)
  assertTrue(rows.any{it.text("event")=="content.refresh_failed"});assertTrue(rows.size<lines.size)
  assertEquals(rows.sortedBy{it.text("timestamp")},rows)
  assertTrue(JsonArray(rows).toString().encodeToByteArray().size<=2048)
 }
}
