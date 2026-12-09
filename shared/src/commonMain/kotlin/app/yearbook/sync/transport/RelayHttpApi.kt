package app.yearbook.sync.transport

import app.yearbook.sync.ByteReader
import app.yearbook.sync.RelayApi
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess

/**
 * Клиент relay-сервера (`:relayServer`).
 * POST {url}/v1/spaces/{space}/blobs — тело: шифротекст; ответ: id.
 * GET  {url}/v1/spaces/{space}/blobs?after=&limit= — ответ: varint(n), затем n × (varint id, varint len, bytes).
 */
class RelayHttpApi(private val http: HttpClient, private val baseUrl: String) : RelayApi {

    override suspend fun push(space: String, blob: ByteArray): Long {
        val r = http.post("$baseUrl/v1/spaces/$space/blobs") {
            contentType(ContentType.Application.OctetStream)
            setBody(blob)
        }
        check(r.status.isSuccess()) { "Relay: ${r.status}" }
        return r.bodyAsText().trim().toLong()
    }

    override suspend fun pull(space: String, after: Long, limit: Int): List<Pair<Long, ByteArray>> {
        val r = http.get("$baseUrl/v1/spaces/$space/blobs") {
            parameter("after", after)
            parameter("limit", limit)
        }
        check(r.status.isSuccess()) { "Relay: ${r.status}" }
        val reader = ByteReader(r.bodyAsBytes())
        return List(reader.varint().toInt()) { reader.varint() to reader.bytes() }
    }
}
