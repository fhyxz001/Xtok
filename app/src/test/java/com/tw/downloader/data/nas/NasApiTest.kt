package com.tw.downloader.data.nas

import com.tw.downloader.data.model.NasVideo
import com.tw.downloader.data.model.PEKTINO
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.ConnectException

/** A stand-in for the NAS service: it answers from memory and records every request it was sent. */
internal class FakeNas(private val handler: (Request) -> Pair<Int, String>) {
    val requests = java.util.concurrent.CopyOnWriteArrayList<Request>()
    val http: OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests += request
        val (code, body) = handler(request)
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fake").body(body.toResponseBody()).build()
    }.build()
    val api = NasApi(http)
}

internal fun Request.bodyText(): String = Buffer().also { body?.writeTo(it) }.readUtf8()

class NasApiTest {
    private val base = "http://192.168.1.10:2617/".toHttpUrl()
    private val nas = NasEndpoint(base, "xt_secret-token")
    private val key = "0123456789abcdef01234567"

    @Test fun discoveryAndPairingNeverCarryACredential() = runBlocking {
        val fake = FakeNas { request ->
            when (request.url.encodedPath) {
                "/api/xtok/hello" -> 200 to """{"service":"xtok-nas","version":1,"api_level":2,"name":"Home","enabled":true,"pairing":true}"""
                "/api/xtok/pair" -> 200 to """{"token":"xt_new","device_id":"d1","name":"Home"}"""
                else -> 404 to ""
            }
        }
        assertEquals("xtok-nas", fake.api.hello(base).service)
        assertEquals("xt_new", fake.api.pair(base, "123456", "Pixel").token)
        assertTrue(fake.requests.all { it.header("Authorization") == null })
        assertEquals("""{"code":"123456","device":"Pixel","platform":"android"}""", fake.requests.last().bodyText())
        assertFalse(nas.toString().contains("secret"))
    }

    @Test fun oldServerKeepsWorkingWithoutTheNewEntryPoints() = runBlocking {
        val fake = FakeNas { 200 to """{"version":1,"sources":["pektino"]}""" }
        val caps = fake.api.capabilities(nas)
        assertEquals(1, caps.apiLevel)
        assertEquals(setOf(PEKTINO), caps.sources)
        assertTrue(caps.features.isEmpty())
        assertNull(caps.services)
        assertEquals("Bearer xt_secret-token", fake.requests.single().header("Authorization"))
    }

    @Test fun unknownAndNullFieldsAreReadAsDefaults() = runBlocking {
        val fake = FakeNas { request ->
            if (request.url.encodedPath.endsWith("/capabilities")) 200 to """{"version":1,"api_level":3,"name":"Home",
                "sources":["pektino","sourcez"],"features":["batch","teleport"],"max_batch":100,
                "services":{"webdav":{"port":5005,"tls":false,"base_path":"/video"},"smb":null,"openlist":null}}"""
            else 200 to """{"tasks":[{"id":"1","title":"t","source":"twiidol","author":null,"status":"running","error":null,"playable":false,
                "received":25,"total":100,"progress":0.25,"speed":2048,"size":null,"created_at":1,"updated_at":2,"media_key":null,
                "cover_url":null,"stream_url":null,"origin":"web"},
                {"id":"2","status":"pending","received":0,"total":null,"progress":null,"speed":null}],"counts":{"pending":1}}"""
        }
        val services = fake.api.capabilities(nas).services
        assertEquals(5005, services?.webdav?.port)
        assertNull(services?.smb)
        val response = fake.api.tasks(nas)
        assertEquals(1, response.counts?.pending)
        val (running, pending) = response.tasks
        assertEquals(.25f, checkNotNull(running.fraction), .001f)
        assertTrue(running.active)
        assertEquals("", running.author)
        // An unknown size must not be shown as a percentage.
        assertNull(pending.fraction)
        assertEquals(0L, pending.speed)
    }

    @Test fun errorsExplainWhatToDoNext() = runBlocking {
        fun failing(code: Int, body: String) = runCatching { runBlocking { FakeNas { code to body }.api.status(nas) } }.exceptionOrNull()
        val refused = failing(410, """{"detail":"配对码已过期"}""") as NasApiException
        assertEquals("配对码已过期", refused.message)
        assertEquals(410, refused.code)
        assertTrue(failing(404, """{"detail":"Not Found"}""")!!.message!!.contains("版本较旧"))
        assertTrue(failing(401, "")!!.message!!.contains("重新配对"))
        assertTrue(failing(200, "<html>router</html>") is NasApiException)
        // FastAPI validation errors are a list, not a sentence.
        assertEquals("NAS 返回 HTTP 422", failing(422, """{"detail":[{"loc":["body"],"msg":"field required"}]}""")!!.message)
        assertFalse(nasFailure(ConnectException("failed to connect to /192.168.1.10")).contains("192.168"))
    }

    @Test fun batchKeepsEveryAnswerNextToItsVideo() = runBlocking {
        val fake = FakeNas {
            202 to """{"results":[{"video_id":"a","ok":true,"task":{"id":"a","status":"pending"},"error":"","code":null},
                {"video_id":"b","ok":false,"task":null,"error":"地址不在允许范围内","code":"invalid"}]}"""
        }
        val video = NasVideo(requestId = "r", source = PEKTINO, videoId = "a", url = "https://video.twimg.com/a.mp4")
        val results = fake.api.submitBatch(nas, listOf(video, video.copy(videoId = "b")))
        assertEquals(listOf(true, false), results.map { it.ok })
        assertEquals("a", results.first().task?.id)
        val sent = fake.requests.single().bodyText()
        assertTrue(sent.startsWith("""{"items":[{"request_id":"r","source":"pektino","video_id":"a""""))
    }

    @Test fun syncAlwaysSendsTheCursorAndDeletionFlag() = runBlocking {
        val fake = FakeNas {
            200 to """{"cursor":42,"changes":[{"kind":"like","key":"1","updated_at":9,"deleted":true,"data":{}}],"has_more":false,"rejected":[]}"""
        }
        val reply = fake.api.sync(nas, 0, listOf(SyncChange("author", "alice", 5, data = JsonObject(mapOf("relation" to JsonPrimitive("follow"))))))
        assertEquals(42L, reply.cursor)
        assertTrue(reply.changes.single().deleted)
        assertEquals("""{"cursor":0,"changes":[{"kind":"author","key":"alice","updated_at":5,"deleted":false,"data":{"relation":"follow"}}]}""",
            fake.requests.single().bodyText())
    }

    @Test fun confirmationIncludesSchemeAndPortEvenWhenDefault() {
        assertEquals("http://192.168.1.10:2617", base.fullAddress())
        assertEquals("https://nas.example.com:443", "https://nas.example.com/".toHttpUrl().fullAddress())
        assertEquals("http://[::1]:80", "http://[::1]/".toHttpUrl().fullAddress())
        assertFalse(base.sameOrigin(base.newBuilder().port(2618).build()))
        assertFalse(base.sameOrigin(base.newBuilder().scheme("https").build()))
    }

    @Test fun missingTaskCannotBeAssumedFinishedWhenTheServerTruncatedTheList() {
        val tasks = List(200) { NasDownloadTask(id = it.toString(), status = "running") }
        assertFalse(NasTaskList(tasks, NasTaskCounts(running = 201)).complete)
        assertFalse(NasTaskList(tasks).complete)
        assertTrue(NasTaskList(tasks, NasTaskCounts(running = 200)).complete)
    }

    @Test fun signedLinksMustStayOnTheConnectedNas() {
        assertEquals("http://192.168.1.10:2617/api/xtok/media/file/$key?exp=1&d=a&sig=b",
            base.signed("/api/xtok/media/file/$key?exp=1&d=a&sig=b").toString())
        assertNull(base.signed("http://192.168.1.66:2617/api/xtok/media/file/$key"))
        assertNull(base.signed("//evil.example/api/xtok/media/file/$key"))
        assertNull(base.signed("/api/xtok/../../admin"))
        assertNull(base.signed(null))
    }

    @Test fun savedMediaAddressesCarryTheKeyAndNoSignature() {
        val file = mediaAddress(key).toHttpUrl()
        val cover = mediaAddress(key, cover = true).toHttpUrl()
        assertEquals("nas.invalid", file.host)
        assertEquals(key, mediaKey(file))
        assertEquals(key, mediaKey(cover))
        assertFalse(isCoverAddress(file))
        assertTrue(isCoverAddress(cover))
        assertNull(file.query)
        assertNull(mediaKey("http://192.168.1.10:2617/api/xtok/downloads/1/file".toHttpUrl()))
    }

    @Test fun expiredLinksAreRenewedOnceFromTheMediaKey() {
        var signature = 0
        val fake = FakeNas { request ->
            when {
                request.url.encodedPath == "/api/xtok/library/$key" -> {
                    signature++
                    200 to """{"key":"$key","cover_url":null,"stream_url":"/api/xtok/media/file/$key?exp=99999999999&sig=$signature"}"""
                }
                request.url.queryParameter("sig") == "2" -> 200 to "video"
                else -> 403 to ""
            }
        }
        val links = NasLinks(fake.api, { nas })
        val player = OkHttpClient.Builder().addInterceptor { links.open(it) }.addInterceptor { chain ->
            fake.http.newCall(chain.request()).execute()
        }.build()
        val response = player.newCall(Request.Builder().url(mediaAddress(key)).header("Range", "bytes=0-").build()).execute()
        assertEquals("video", response.use { it.body!!.string() })
        assertEquals(2, signature)
        val last = fake.requests.last()
        assertEquals("bytes=0-", last.header("Range"))
        assertNull(last.header("Authorization"))
    }

    @Test fun probesSendNoCredentialAndRecognizeServices() = runBlocking {
        val fake = FakeNas { request ->
            when {
                request.url.port == 5005 && request.method == "PROPFIND" -> 401 to ""
                request.url.encodedPath == "/api/public/settings" -> 200 to """{"code":200,"message":"success","data":{"version":"v4"}}"""
                request.url.encodedPath == "/api/xtok/hello" -> 404 to "{}"
                request.url.encodedPath == "/api/xtok/capabilities" -> 401 to """{"detail":"访问密钥错误"}"""
                else -> throw ConnectException()
            }
        }
        val probe = NasProbe(fake.api, fake.http) { _, port, _ -> port == 445 }
        assertEquals(ProbeOutcome.Found(5005, false), probe.webdav("192.168.1.10", null))
        assertEquals(ProbeOutcome.Found(5244, false), probe.openList("192.168.1.10", null))
        assertEquals(ProbeOutcome.Found(445, false), probe.smb("192.168.1.10", null))
        assertEquals(ProbeOutcome.Legacy, probe.download(base))
        assertTrue(probe.webdav("192.168.1.10", NasServiceHint(port = 9000)) is ProbeOutcome.Missing)
        // A port no address can have falls back to the usual ones.
        assertEquals(ProbeOutcome.Found(5005, false), probe.webdav("192.168.1.10", NasServiceHint(port = 99_999)))
        assertTrue(fake.requests.all { it.header("Authorization") == null })
    }

    @Test fun anotherWebSiteOnThePortIsNotMistakenForTheNas() = runBlocking {
        val fake = FakeNas { 200 to "<html>router</html>" }
        assertTrue(NasProbe(fake.api, fake.http).download(base) is ProbeOutcome.Missing)
        assertTrue(NasProbe(fake.api, fake.http).openList("192.168.1.10", null) is ProbeOutcome.Missing)
        assertTrue(NasProbe(fake.api, fake.http).webdav("192.168.1.10", null) is ProbeOutcome.Missing)
    }

    @Test fun scanFindsTheServiceAndReportsProgressForEveryAddress() = runBlocking {
        val fake = FakeNas { request ->
            if (request.url.host == "192.168.1.10") 200 to """{"service":"xtok-nas","name":"Home"}""" else throw IOException("closed")
        }
        val found = java.util.concurrent.CopyOnWriteArrayList<FoundNas>()
        val steps = java.util.concurrent.atomic.AtomicInteger()
        scanLan(lanCandidates("192.168.1.5", 24), fake.api, { host, port, _ -> port == XTOK_PORT && host in setOf("192.168.1.10", "192.168.1.11") },
            { steps.incrementAndGet() }) { found += it }
        assertEquals(listOf("192.168.1.10"), found.map { it.address.host })
        assertEquals("Home", found.single().name)
        assertEquals(253, steps.get())
    }

    @Test fun publicHostsNeverProbeCleartextServices() = runBlocking {
        val fake = FakeNas { 200 to "{}" }
        var tcpCalled = false
        val probe = NasProbe(fake.api, fake.http) { _, _, _ -> tcpCalled = true; true }
        assertTrue(probe.webdav("nas.example.com", null) is ProbeOutcome.Missing)
        assertTrue(probe.webdav("nas.example.com", NasServiceHint(port = 5005, tls = false)) is ProbeOutcome.Missing)
        assertTrue(probe.openList("nas.example.com", null) is ProbeOutcome.Missing)
        assertTrue(probe.openList("nas.example.com", NasServiceHint(port = 5244, tls = false)) is ProbeOutcome.Missing)
        assertTrue(probe.smb("nas.example.com", null) is ProbeOutcome.Missing)
        assertFalse(tcpCalled)
        assertTrue(fake.requests.all { it.url.isHttps })
    }
}
