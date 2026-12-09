package dev.openchatui.artifacts

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import dev.openchatui.ui.foundation.OpenChatLinks
import java.io.File
import java.io.FileNotFoundException

/**
 * A minimal read-only provider for files written by [TemporaryArtifactFile], so Share and
 * "Open with" can hand them to other apps without exposing any other path.
 */
public class ArtifactFileProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun resolve(uri: Uri): File {
        val context = context ?: throw FileNotFoundException("No context")
        val root = TemporaryArtifactFile.directory(context.cacheDir).canonicalFile
        val segments = uri.pathSegments
        if (segments.size != 2) throw FileNotFoundException("Unknown file")
        val file = File(File(root, segments[0]), segments[1]).canonicalFile
        if (file.parentFile?.parentFile != root || !file.isFile) throw FileNotFoundException("Unknown file")
        return file
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Files are read-only")
        return ParcelFileDescriptor.open(resolve(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = FileTypes.mimeType(uri.lastPathSegment ?: "")

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val file = resolve(uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(columns)
        cursor.addRow(
            columns.map<String, Any?> { column ->
                when (column) {
                    OpenableColumns.DISPLAY_NAME -> file.name
                    OpenableColumns.SIZE -> file.length()
                    else -> null
                }
            }.toTypedArray(),
        )
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    public companion object {
        /** The `content://` link for a file written by [TemporaryArtifactFile]. */
        public fun uriFor(context: Context, file: File): Uri = Uri.Builder()
            .scheme("content")
            .authority("${context.packageName}.openchat.artifacts")
            .appendPath(file.parentFile?.name ?: "item")
            .appendPath(file.name)
            .build()

        /** Opens the system share sheet for [file]. */
        public fun share(context: Context, file: File, mimeType: String): Boolean {
            val uri = uriFor(context, file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            return OpenChatLinks.start(context, Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }

        /** Opens [file] in another app that can view it. Returns `false` when none can. */
        public fun openWith(context: Context, file: File, mimeType: String): Boolean {
            val view = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uriFor(context, file), mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            return OpenChatLinks.start(context, view)
        }
    }
}
