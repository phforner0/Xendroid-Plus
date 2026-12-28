package xendroid.emulator

import androidx.annotation.Keep
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Keep
class HttpResponse(
    @JvmField val statusCode: Int,
    @JvmField val body: ByteArray,
    @JvmField val error: String?
)

@Keep
object XLiveHttpBridge {

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val FORM_BINARY_MEDIA_TYPE = "application/x-www-form-urlencoded".toMediaType()
    private const val USER_AGENT = "xenia"
    private const val MAX_RESPONSE_BYTES = 24 * 1024 * 1024 // 24 MiB safety cap

    private val client: OkHttpClient = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    @JvmStatic
    fun cancelAll() {
        client.dispatcher.cancelAll()
    }

    private fun normalizeUrl(url: String): String {
        val trimmed = url.trim()
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "http://$trimmed"
        }
    }

    private fun clientWithTimeout(timeoutSec: Int): OkHttpClient {
        if (timeoutSec <= 0) return client
        val sec = timeoutSec.toLong()
        return client.newBuilder()
            .connectTimeout(minOf(sec, 10L), TimeUnit.SECONDS)
            .readTimeout(sec, TimeUnit.SECONDS)
            .writeTimeout(sec, TimeUnit.SECONDS)
            .callTimeout(sec, TimeUnit.SECONDS)
            .build()
    }

    private fun readBoundedBytes(response: Response): ByteArray {
        val body = response.body ?: return ByteArray(0)
        val contentLength = body.contentLength()
        if (contentLength > MAX_RESPONSE_BYTES) {
            throw IOException("HTTP response exceeds ${MAX_RESPONSE_BYTES} byte limit")
        }
        val source = body.source()
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = source.read(buf)
            if (n <= 0) break
            total += n
            if (total > MAX_RESPONSE_BYTES) {
                throw IOException("HTTP response exceeds ${MAX_RESPONSE_BYTES} byte limit")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun executeRequest(httpClient: OkHttpClient, request: Request): HttpResponse {
        return try {
            httpClient.newCall(request).execute().use { response ->
                val bytes = readBoundedBytes(response)
                HttpResponse(response.code, bytes, null)
            }
        } catch (t: Throwable) {
            HttpResponse(0, ByteArray(0), t.message ?: t.javaClass.simpleName)
        }
    }

    @JvmStatic
    fun get(url: String, timeoutSec: Int): HttpResponse {
        val request = try {
            val normalized = normalizeUrl(url)
            Request.Builder()
                .url(normalized)
                .get()
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json, application/octet-stream, */*")
                .build()
        } catch (t: Throwable) {
            return HttpResponse(0, ByteArray(0), t.message ?: "Invalid URL")
        }
        return executeRequest(clientWithTimeout(timeoutSec), request)
    }

    @JvmStatic
    fun postJson(url: String, jsonBody: String): HttpResponse {
        val request = try {
            val normalized = normalizeUrl(url)
            val body = jsonBody.toRequestBody(JSON_MEDIA_TYPE)
            Request.Builder()
                .url(normalized)
                .post(body)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build()
        } catch (t: Throwable) {
            return HttpResponse(0, ByteArray(0), t.message ?: "Invalid URL")
        }
        return executeRequest(client, request)
    }

    @JvmStatic
    fun postBinary(url: String, data: ByteArray): HttpResponse {
        val request = try {
            val normalized = normalizeUrl(url)
            val body = data.toRequestBody(FORM_BINARY_MEDIA_TYPE)
            Request.Builder()
                .url(normalized)
                .post(body)
                .header("User-Agent", USER_AGENT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .build()
        } catch (t: Throwable) {
            return HttpResponse(0, ByteArray(0), t.message ?: "Invalid URL")
        }
        val uploadClient = client.newBuilder()
            .writeTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .build()
        return executeRequest(uploadClient, request)
    }

    @JvmStatic
    fun delete(url: String): HttpResponse {
        val request = try {
            val normalized = normalizeUrl(url)
            Request.Builder()
                .url(normalized)
                .delete()
                .header("User-Agent", USER_AGENT)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .build()
        } catch (t: Throwable) {
            return HttpResponse(0, ByteArray(0), t.message ?: "Invalid URL")
        }
        val delClient = client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
        return executeRequest(delClient, request)
    }

    @JvmStatic
    fun heartbeat(url: String): Boolean {
        val request = try {
            val normalized = normalizeUrl(url)
            Request.Builder()
                .url(normalized)
                .head()
                .header("User-Agent", USER_AGENT)
                .build()
        } catch (_: Throwable) {
            return false
        }
        val hbClient = client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
        return try {
            hbClient.newCall(request).execute().use { response ->
                response.code in 200..399
            }
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun getMulti(urls: Array<String>, timeoutSec: Int): Array<HttpResponse> {
        if (urls.isEmpty()) return emptyArray()
        val results = java.util.concurrent.atomic.AtomicReferenceArray<HttpResponse>(urls.size)
        for (i in urls.indices) {
            results.set(i, HttpResponse(0, ByteArray(0), "Not executed"))
        }
        val calls = arrayOfNulls<Call>(urls.size)
        val latch = CountDownLatch(urls.size)
        val effectiveTimeoutSec = if (timeoutSec > 0) timeoutSec else 15
        val httpClient = clientWithTimeout(effectiveTimeoutSec)

        for (i in urls.indices) {
            val request = try {
                val normalized = normalizeUrl(urls[i])
                Request.Builder()
                    .url(normalized)
                    .get()
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/octet-stream, */*")
                    .build()
            } catch (t: Throwable) {
                results.set(i, HttpResponse(0, ByteArray(0), t.message ?: "Invalid URL"))
                latch.countDown()
                continue
            }

            try {
                val call = httpClient.newCall(request)
                calls[i] = call
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        results.set(i, HttpResponse(0, ByteArray(0), e.message ?: e.javaClass.simpleName))
                        latch.countDown()
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.use { res ->
                            val bytes = try {
                                readBoundedBytes(res)
                            } catch (t: Throwable) {
                                results.set(i, HttpResponse(res.code, ByteArray(0), t.message))
                                latch.countDown()
                                return
                            }
                            results.set(i, HttpResponse(res.code, bytes, null))
                        }
                        latch.countDown()
                    }
                })
            } catch (t: Throwable) {
                results.set(i, HttpResponse(0, ByteArray(0), t.message ?: t.javaClass.simpleName))
                latch.countDown()
            }
        }

        val waitSec = (effectiveTimeoutSec.toLong() * ((urls.size + 4) / 5).coerceAtLeast(1) + 10L)
            .coerceAtMost(60L)
        if (!latch.await(waitSec, TimeUnit.SECONDS)) {
            for (i in calls.indices) {
                calls[i]?.cancel()
            }
        }
        return Array(urls.size) { i ->
            results.get(i) ?: HttpResponse(0, ByteArray(0), "Timed out")
        }
    }
}
