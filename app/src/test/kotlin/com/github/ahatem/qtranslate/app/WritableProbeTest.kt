package com.github.ahatem.qtranslate.app

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WritableProbeTest {

    @Test
    fun `a writable folder passes and keeps no probe file`() {
        val dir = Files.createTempDirectory("qt-probe").toFile()
        try {
            assertTrue(canCreateFilesIn(dir))
            assertEquals(0, dir.listFiles()!!.size, "the probe file is removed")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a path that is not a folder fails`() {
        val dir = Files.createTempDirectory("qt-probe").toFile()
        try {
            assertFalse(canCreateFilesIn(File(dir, "missing")))
            val file = File(dir, "plain.txt").apply { writeText("x") }
            assertFalse(canCreateFilesIn(file))
        } finally {
            dir.deleteRecursively()
        }
    }
}
