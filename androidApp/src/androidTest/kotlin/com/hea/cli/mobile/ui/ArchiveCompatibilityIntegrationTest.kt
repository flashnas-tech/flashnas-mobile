package com.hea.cli.mobile.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Input is downloaded by real HTTP from the newly built isolated Server; no mocked ZIP. */
@RunWith(AndroidJUnit4::class)
class ArchiveCompatibilityIntegrationTest {
    @Test fun standardAndroidStreamingReaderAcceptsServerArchive() {
        val args = InstrumentationRegistry.getArguments()
        require(args.getString("acceptanceArchive") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.getExternalFilesDir(null), args.getString("acceptanceArchiveFile") ?: "zip-fixed-small.zip")
        val expectedEntry = args.getString("acceptanceArchiveEntry") ?: "Transfer-Resume/transfer-random-8m.bin"
        val expectedBytes = args.getString("acceptanceArchiveBytes")?.toLong() ?: 8388608L
        val expected = requireNotNull(args.getString("acceptanceArchiveSha256"))
        var count = 0
        ZipInputStream(file.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory) {
                    assertEquals(expectedEntry, entry.name)
                    val digest = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(65536)
                    var length = 0L
                    while (true) {
                        val n = zip.read(buffer); if (n < 0) break
                        length += n; digest.update(buffer, 0, n)
                    }
                    assertEquals(expectedBytes, length)
                    assertEquals(expected, digest.digest().joinToString("") { "%02x".format(it) })
                    count++
                }
                zip.closeEntry()
            }
        }
        assertEquals(1, count)
    }
}
