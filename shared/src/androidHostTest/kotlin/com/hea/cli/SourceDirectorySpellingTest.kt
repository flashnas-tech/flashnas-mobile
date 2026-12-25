package com.hea.cli

import com.hea.cli.mobile.fs.SourceDirectorySpelling
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CancellationException
import kotlin.test.*

class SourceDirectorySpellingTest {
    private fun fixture(block: (File) -> Unit) {
        val repository = generateSequence(File(requireNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "deployment").isDirectory && File(it, "AGENTS.md").isFile }
        val ground = File(repository, "deployment/testgrounds/source-directory-spelling").apply { mkdirs() }
        val root = Files.createTempDirectory(ground.toPath(), "case-").toFile()
        try { block(root) } finally { assertTrue(root.deleteRecursively()) }
    }

    @Test fun aliasesUseDirectoryEntriesOnlyWhenTheyReferToTheSameDirectory() = fixture { root ->
        root.resolve("Pictures/WeiXin").mkdirs()
        val resolver = SourceDirectorySpelling()
        assertEquals(listOf("Pictures", "WeiXin"), resolver.resolve(root, "external_primary", "Pictures/WeiXin/"))
        for (path in listOf("pictures/weixin", "pictureS/WEIXIN")) {
            if (root.resolve(path).exists()) {
                repeat(3) { assertEquals(listOf("Pictures", "WeiXin"), resolver.resolve(root, "external_primary", path)) }
            } else assertFailsWith<IOException> { resolver.resolve(root, "external_primary", path) }
        }
    }

    @Test fun preservesUnicodeAndStorageRootIsNotPartOfTheResult() = fixture { root ->
        root.resolve("旅行 空格/Été").mkdirs()
        val resolver = SourceDirectorySpelling()
        assertEquals(listOf("旅行 空格", "Été"), resolver.resolve(root, "ABCD-1234", "旅行 空格/Été/"))
        assertEquals(emptyList(), resolver.resolve(root, "external_primary", ""))
        assertFailsWith<IllegalArgumentException> { resolver.resolve(root, "external_primary", "../Pictures") }
    }

    @Test fun deletedOrReplacedDirectoriesDoNotUseCachedIdentity() = fixture { root ->
        val directory = root.resolve("Pictures").apply { mkdir() }
        val resolver = SourceDirectorySpelling()
        assertEquals(listOf("Pictures"), resolver.resolve(root, "external_primary", "Pictures"))
        assertTrue(directory.delete())
        assertFailsWith<IOException> { resolver.resolve(root, "external_primary", "Pictures") }
        directory.writeText("not a directory")
        assertFailsWith<IOException> { resolver.resolve(root, "external_primary", "Pictures") }
    }

    @Test fun caseOnlyRenameRefreshesCachedSpelling() = fixture { root ->
        root.resolve("Pictures").mkdir()
        val resolver = SourceDirectorySpelling()
        resolver.resolve(root, "external_primary", "Pictures")
        Files.move(root.resolve("Pictures").toPath(), root.resolve("temporary").toPath())
        Files.move(root.resolve("temporary").toPath(), root.resolve("pictureS").toPath())
        if (root.resolve("Pictures").exists()) {
            assertEquals(listOf("pictureS"), resolver.resolve(root, "external_primary", "Pictures"))
        } else assertFailsWith<IOException> { resolver.resolve(root, "external_primary", "Pictures") }
        assertEquals(listOf("pictureS"), resolver.resolve(root, "external_primary", "pictureS"))
    }

    @Test fun symbolicLinksCannotTurnIntoBackupDirectoryAliases() = fixture { root ->
        root.resolve("Actual").mkdir()
        Files.createSymbolicLink(root.resolve("Alias").toPath(), root.resolve("Actual").toPath())
        assertFailsWith<IOException> { SourceDirectorySpelling().resolve(root, "external_primary", "Alias") }
    }

    @Test fun cancellationIsNotReportedAsMissingDirectory() = fixture { root ->
        root.resolve("Pictures").mkdir()
        assertFailsWith<CancellationException> {
            SourceDirectorySpelling { throw CancellationException("cancelled") }.resolve(root, "external_primary", "Pictures")
        }
    }
}
