package com.nuvio.tv.core.server

import com.nuvio.tv.core.iptv.XtreamAccountInfo
import com.nuvio.tv.core.iptv.XtreamCredentials
import com.nuvio.tv.core.iptv.XtreamStreamFormat
import com.nuvio.tv.core.iptv.XtreamVerifyResult
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class XtreamConfigServerTest {
    private lateinit var server: XtreamConfigServer
    private lateinit var client: OkHttpClient
    private var savedCredentials: XtreamCredentials? = null
    private var savedInfo: XtreamAccountInfo? = null

    @Before
    fun setUp() {
        savedCredentials = null
        savedInfo = null
        server = XtreamConfigServer.startOnAvailablePort(
            statusProvider = {
                XtreamConfigServer.XtreamStatusSnapshot(
                    configured = savedCredentials != null,
                    host = savedCredentials?.let { "iptv.example.com:8080" },
                    preferredFormat = savedCredentials?.preferredFormat ?: XtreamStreamFormat.HLS_M3U8,
                    accountInfo = savedInfo,
                )
            },
            verifyAccount = { creds ->
                if (creds.password == "good-pass") {
                    XtreamVerifyResult.Success(
                        XtreamAccountInfo(
                            status = "Active",
                            expDate = "1893456000",
                            activeCons = 1,
                            maxConnections = 2,
                        ),
                    )
                } else {
                    XtreamVerifyResult.Failure("Unauthorized", httpCode = 401)
                }
            },
            onAccountSaved = { creds, info ->
                savedCredentials = creds
                savedInfo = info
            },
            onAccountCleared = {
                savedCredentials = null
                savedInfo = null
            },
            startPort = 8860,
        ) ?: error("Failed to start XtreamConfigServer")

        client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    @After
    fun tearDown() {
        server.stop()
    }

    private fun baseUrl() = "http://127.0.0.1:${server.listeningPort}"

    @Test
    fun rejectsMissingOrInvalidTokenWith403() {
        val noToken = Request.Builder().url("${baseUrl()}/api/status").get().build()
        client.newCall(noToken).execute().use { resp ->
            assertEquals(403, resp.code)
        }

        val badToken = Request.Builder()
            .url("${baseUrl()}/")
            .header("X-Session-Token", "deadbeef")
            .get()
            .build()
        client.newCall(badToken).execute().use { resp ->
            assertEquals(403, resp.code)
        }
    }

    @Test
    fun savesValidAccountClearsCleanlyAndNeverLeaksCredentialsOverKeepAlive() {
        val jsonType = "application/json; charset=utf-8".toMediaType()
        val secretUser = "secret_user_991"
        val secretPass = "good-pass"

        val saveReq = Request.Builder()
            .url("${baseUrl()}/api/account")
            .header("X-Session-Token", server.sessionToken)
            .post(
                """{"serverUrl":"http://iptv.example.com:8080","username":"$secretUser","password":"$secretPass","preferredFormat":"ts"}"""
                    .toRequestBody(jsonType),
            )
            .build()
        client.newCall(saveReq).execute().use { resp ->
            assertEquals(200, resp.code)
            val body = resp.body?.string().orEmpty()
            assertTrue(body.contains("\"configured\":true"))
            assertFalse("Response must not echo username", body.contains(secretUser))
            assertFalse("Response must not echo password", body.contains(secretPass))
        }

        val statusReq = Request.Builder()
            .url("${baseUrl()}/api/status")
            .header("X-Session-Token", server.sessionToken)
            .get()
            .build()
        client.newCall(statusReq).execute().use { resp ->
            assertEquals(200, resp.code)
            val body = resp.body?.string().orEmpty()
            assertTrue(body.contains("\"configured\":true"))
            assertFalse(body.contains(secretUser))
            assertFalse(body.contains(secretPass))
        }

        val clearReq = Request.Builder()
            .url("${baseUrl()}/api/account/clear")
            .header("X-Session-Token", server.sessionToken)
            .post("{}".toRequestBody(jsonType))
            .build()
        client.newCall(clearReq).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        // Verify keep-alive connection stays clean after POST /api/account/clear with body "{}"
        client.newCall(statusReq).execute().use { resp ->
            assertEquals(200, resp.code)
            val body = resp.body?.string().orEmpty()
            assertTrue(body.contains("\"configured\":false"))
        }
    }

    @Test
    fun rejectsInvalidJsonAndBlankFieldsWith400() {
        val jsonType = "application/json; charset=utf-8".toMediaType()
        val badReq = Request.Builder()
            .url("${baseUrl()}/api/account")
            .header("X-Session-Token", server.sessionToken)
            .post("""{"serverUrl":"not a url","username":"","password":""}""".toRequestBody(jsonType))
            .build()
        client.newCall(badReq).execute().use { resp ->
            assertEquals(400, resp.code)
        }
    }
}
