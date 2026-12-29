package com.nuvio.tv.core.server

import com.google.gson.Gson
import fi.iki.elonen.NanoHTTPD
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class RestoreRequestStatus {
    PENDING,
    CONFIRMED,
    REJECTED,
}

data class PendingRestoreRequest(
    val id: String,
    val payload: LocalBackupPayload,
    val summary: LocalBackupSummary,
)

/**
 * Local LAN NanoHTTPD server for exporting and importing token-free JSON backups from a phone.
 * Uploaded backups are NEVER applied automatically; they enter a pending state until confirmed
 * via D-pad on the TV screen.
 */
class LocalBackupConfigServer(
    private val backupJsonProvider: () -> String,
    private val onRestorePending: (PendingRestoreRequest) -> Unit,
    port: Int = 8093,
) : NanoHTTPD(port) {
    private val gson = Gson()
    private val statuses = ConcurrentHashMap<String, Pair<RestoreRequestStatus, String>>()

    fun markRestoreConfirmed(id: String, message: String = "Pengaturan berhasil dipulihkan di TV.") {
        statuses[id] = RestoreRequestStatus.CONFIRMED to message
    }

    fun markRestoreRejected(id: String, message: String = "Restore dibatalkan di TV.") {
        statuses[id] = RestoreRequestStatus.REJECTED to message
    }

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri
        return when {
            session.method == Method.GET && uri == "/" -> serveWebPage()
            session.method == Method.GET && uri == "/api/backup" -> serveBackupDownload()
            session.method == Method.POST && uri == "/api/restore" -> handleRestoreUpload(session)
            session.method == Method.GET && uri.startsWith("/api/status/") -> {
                val id = uri.removePrefix("/api/status/").trim()
                serveRestoreStatus(id)
            }
            else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found")
        }
    }

    private fun serveWebPage(): Response =
        newFixedLengthResponse(
            Response.Status.OK,
            "text/html; charset=utf-8",
            LocalBackupWebPage.html(),
        )

    private fun serveBackupDownload(): Response {
        val json = runCatching { backupJsonProvider() }.getOrElse { error ->
            return errorResponse(
                status = Response.Status.INTERNAL_ERROR,
                message = error.message ?: "Gagal membuat backup lokal.",
            )
        }
        val dateStamp = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val response = newFixedLengthResponse(
            Response.Status.OK,
            "application/json; charset=utf-8",
            json,
        )
        response.addHeader(
            "Content-Disposition",
            "attachment; filename=\"nuvio-tv-backup-$dateStamp.json\"",
        )
        response.addHeader("Cache-Control", "no-store")
        return response
    }

    private fun handleRestoreUpload(session: IHTTPSession): Response {
        val contentLength = session.headers["content-length"]?.toLongOrNull() ?: 0L
        if (contentLength <= 0L) {
            return errorResponse(Response.Status.BAD_REQUEST, "Isi file backup kosong.")
        }
        if (contentLength > LocalBackupSerializer.MAX_BACKUP_PAYLOAD_BYTES.toLong()) {
            return errorResponse(
                Response.Status.PAYLOAD_TOO_LARGE,
                "Ukuran file backup melebihi batas maksimal ${LocalBackupSerializer.MAX_BACKUP_PAYLOAD_BYTES / 1024} KB.",
            )
        }

        val rawBody = readUtf8Body(session, contentLength.toInt())
        return when (val result = LocalBackupSerializer.parseAndValidate(rawBody)) {
            is LocalBackupValidationResult.Invalid -> {
                errorResponse(Response.Status.BAD_REQUEST, result.message)
            }
            is LocalBackupValidationResult.Valid -> {
                val id = UUID.randomUUID().toString()
                statuses[id] = RestoreRequestStatus.PENDING to "Menunggu konfirmasi di layar TV..."
                onRestorePending(PendingRestoreRequest(id = id, payload = result.payload, summary = result.summary))
                val body = gson.toJson(
                    mapOf(
                        "id" to id,
                        "status" to RestoreRequestStatus.PENDING.name.lowercase(Locale.ROOT),
                        "summary" to mapOf(
                            "addonCount" to result.summary.addonCount,
                            "hasAddonsSection" to result.summary.hasAddonsSection,
                            "hasPlayerSection" to result.summary.hasPlayerSection,
                            "hasLayoutThemeSection" to result.summary.hasLayoutThemeSection,
                        ),
                    ),
                )
                newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", body)
            }
        }
    }

    private fun serveRestoreStatus(id: String): Response {
        val entry = statuses[id]
            ?: return errorResponse(Response.Status.NOT_FOUND, "ID permintaan tidak ditemukan.")
        val body = gson.toJson(
            mapOf(
                "id" to id,
                "status" to entry.first.name.lowercase(Locale.ROOT),
                "message" to entry.second,
            ),
        )
        return newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", body)
    }

    private fun errorResponse(status: Response.Status, message: String): Response =
        newFixedLengthResponse(
            status,
            "application/json; charset=utf-8",
            gson.toJson(mapOf("error" to message)),
        )

    private fun readUtf8Body(session: IHTTPSession, length: Int): String {
        val buffer = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = session.inputStream.read(buffer, offset, length - offset)
            if (read <= 0) break
            offset += read
        }
        return String(buffer, 0, offset, StandardCharsets.UTF_8)
    }

    companion object {
        fun startOnAvailablePort(
            backupJsonProvider: () -> String,
            onRestorePending: (PendingRestoreRequest) -> Unit,
            startPort: Int = 8093,
            maxAttempts: Int = 10,
        ): LocalBackupConfigServer? {
            for (port in startPort until startPort + maxAttempts) {
                try {
                    val server = LocalBackupConfigServer(
                        backupJsonProvider = backupJsonProvider,
                        onRestorePending = onRestorePending,
                        port = port,
                    )
                    server.start(SOCKET_READ_TIMEOUT, false)
                    return server
                } catch (_: Exception) {
                }
            }
            return null
        }
    }
}
