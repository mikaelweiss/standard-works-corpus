package dev.openchatui.models

import java.util.logging.Level
import java.util.logging.Logger

/**
 * Thin wrapper over `java.util.logging` so every module logs technical diagnostics the same way.
 * Android forwards `java.util.logging` records to logcat.
 *
 * Diagnostics (HTTP status codes, URLs, raw payloads, exception descriptions) belong here, never
 * in user-facing copy. Never log API keys or other secrets.
 */
public class OpenChatLog(public val category: String) {
    private val logger: Logger = Logger.getLogger("$SUBSYSTEM.$category")

    public fun debug(message: String) {
        logger.log(Level.FINE, message)
    }

    public fun info(message: String) {
        logger.log(Level.INFO, message)
    }

    public fun error(message: String) {
        logger.log(Level.SEVERE, message)
    }

    public companion object {
        public const val SUBSYSTEM: String = "OpenChatUI"
    }
}
