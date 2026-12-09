package dev.openchatui.core

import java.io.File
import java.nio.file.Files

/** A fresh empty directory under the system temp directory. */
internal fun temporaryDirectory(): File = Files.createTempDirectory("OpenChatCoreTests-").toFile()

internal inline fun <T> withTemporaryDirectory(block: (File) -> T): T {
    val directory = temporaryDirectory()
    try {
        return block(directory)
    } finally {
        directory.deleteRecursively()
    }
}
