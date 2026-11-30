package com.kilombino.kilowallet.app

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.*
import kotlin.test.*

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class ArkFileWriterTest {
    @Test fun reportsRejectedConfigAndDatabaseWrites() {
        val root = NSTemporaryDirectory().trimEnd('/') + "/kilowallet-test-" + NSUUID().UUIDString
        val fm = NSFileManager.defaultManager
        check(fm.createDirectoryAtPath(root, false, null, null))
        try {
            val cfg = "$root/owner/config.toml"
            val db = "$root/owner/db.sqlite"
            ArkFileWriter.writeText(cfg, "fixture")
            ArkFileWriter.writeBytes(db, byteArrayOf(0, 1, -1))
            assertContentEquals("fixture".encodeToByteArray(), NSData.create(contentsOfFile = cfg)?.toBytes())
            assertContentEquals(byteArrayOf(0, 1, -1), NSData.create(contentsOfFile = db)?.toBytes())
            // A directory cannot be replaced by an atomic write of a regular file.
            val bad = "$root/owner"
            assertFailsWith<IllegalStateException> { ArkFileWriter.writeText(bad, "fixture") }
            assertFailsWith<IllegalStateException> { ArkFileWriter.writeBytes(bad, byteArrayOf(2)) }
            // An existing regular file cannot serve as a parent directory.
            assertFailsWith<IllegalStateException> { ArkFileWriter.writeBytes("$db/nested", byteArrayOf(3)) }
            assertContentEquals(byteArrayOf(0, 1, -1), NSData.create(contentsOfFile = db)?.toBytes())
        } finally {
            fm.removeItemAtPath(root, null)
        }
    }
}
