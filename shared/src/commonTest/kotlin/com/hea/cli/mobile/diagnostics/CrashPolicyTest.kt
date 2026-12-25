package com.hea.cli.mobile.diagnostics

import kotlin.test.*
import kotlinx.serialization.json.*

class CrashPolicyTest {
    private val base = """{"reportId":"0123456789abcdef","platform":"android","source":"android_handler","kind":"jvm_uncaught","receivedAtMs":100,"model":"Pixel 9","osVersion":"15","appVersion":"1.0.0","build":"1"}"""
    @Test fun privacyWhitelistRemovesMessagesIdentityAndUnknownFrameFields() {
        val input = Json.parseToJsonElement(base).jsonObject.toMutableMap().apply {
            put("message", JsonPrimitive("PRIVATE_SENTINEL https://x/?token=secret"))
            put("userId", JsonPrimitive("PRIVATE_SENTINEL"))
            put("frames", Json.parseToJsonElement("""[{"class":"example.Crash","method":"run","file":"/private/PRIVATE_SENTINEL.kt","line":42,"thread":"PRIVATE_SENTINEL"}]"""))
        }
        val out = assertNotNull(CrashPolicy.normalize(JsonObject(input).toString()))
        assertFalse(out.contains("PRIVATE_SENTINEL")); assertFalse(out.contains("token"))
        assertTrue(out.contains("example.Crash")); assertTrue(out.contains("Pixel 9"))
    }
    @Test fun malformedAndCrossPlatformInputsFailClosed() {
        assertNull(CrashPolicy.normalize("{"))
        assertNull(CrashPolicy.normalize(base.replace("android_handler", "ios_metrickit")))
        assertNull(CrashPolicy.normalize(base.replace("jvm_uncaught", "user_killed")))
    }
    @Test fun boundedFramesAndUnknownVersionsAreHonest() {
        val input = Json.parseToJsonElement(base).jsonObject.toMutableMap()
        input["frames"] = JsonArray(List(200) { buildJsonObject { put("method", "frame$it") } })
        val out = Json.parseToJsonElement(CrashPolicy.normalize(JsonObject(input).toString())!!).jsonObject
        assertEquals(128, out["frames"]!!.jsonArray.size)
        assertEquals("bounded_stack", out["completeness"]!!.jsonPrimitive.content)
        assertFalse(out.containsKey("occurredAtMs"))
    }
    @Test fun reportsAboveFormerByteLimitAreAcceptedAndStillFiltered() {
        val large = " ".repeat(256 * 1024) + base
        assertNotNull(CrashPolicy.normalize(large))
        val fields = Json.parseToJsonElement(base).jsonObject.toMutableMap()
        fields["message"] = JsonPrimitive("PRIVATE_SENTINEL".repeat(16384))
        val safe = assertNotNull(CrashPolicy.normalize(JsonObject(fields).toString()))
        assertFalse(safe.contains("PRIVATE_SENTINEL"))
    }
    @Test fun nativeIosSourceRetainsTechnicalFramesAndRejectsPrivateFields() {
        val input = """{"reportId":"0123456789abcdef","platform":"ios","source":"ios_native","kind":"native_crash","receivedAtMs":100,"occurredAtMs":99,"model":"iPhone17,1","osVersion":"18.0","reason":"PRIVATE_SENTINEL","frames":[{"imageUuid":"11111111-2222-3333-4444-555555555555","offset":123,"path":"/Users/PRIVATE_SENTINEL"}]}"""
        val output = assertNotNull(CrashPolicy.normalize(input))
        assertFalse(output.contains("PRIVATE_SENTINEL"))
        val row = Json.parseToJsonElement(output).jsonObject
        assertEquals("ios_native", row["source"]!!.jsonPrimitive.content)
        assertEquals(123, row["frames"]!!.jsonArray.single().jsonObject["offset"]!!.jsonPrimitive.int)
        assertEquals(99, row["occurredAtMs"]!!.jsonPrimitive.int)
    }
    @Test fun ageIsTheOnlyRetentionLimit() {
        val now = CrashPolicy.retentionMillis + 1000
        val files = List(25) { CrashFile("$it", 4 * 1024 * 1024L, now - it) }
        assertEquals(files.map { it.name }, CrashPolicy.keep(files, now))
        assertEquals(listOf("huge"), CrashPolicy.keep(listOf(CrashFile("old", 10, 0), CrashFile("huge", Long.MAX_VALUE, now)), now))
    }
}
