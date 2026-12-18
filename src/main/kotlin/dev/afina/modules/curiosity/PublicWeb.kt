package dev.afina.modules.curiosity

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * Public-source lookup used by the curiosity module on the phone.
 * It is completely separate from the Docker execution sandbox: this path may
 * reach public HTTPS APIs, while experiments may not use the network at all.
 */
data class PublicWork(
    val openAlexId: String,
    val title: String,
    val url: String,
    val doi: String,
    val publishedAt: Long,
    val publishedLabel: String,
    val authors: String,
    val abstractText: String,
    val citedBy: Int,
    val retracted: Boolean,
    val recordSha256: String,
)

data class WikiHit(
    val title: String,
    val url: String,
    val snippet: String,
    val timestampMs: Long,
)

data class WikiSummary(
    val title: String,
    val extract: String,
    val timestampMs: Long,
    val contentSha256: String,
)

data class HttpFetch(
    val status: Int,
    val body: String,
    val finalUrl: String,
    val sha256: String,
)

object PublicWeb {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun sha256Text(text: String): String = sha256(text.toByteArray(Charsets.UTF_8))

    private fun isPrivateAddress(address: InetAddress): Boolean =
        address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress ||
            (address.address.size == 4 && address.address[0] == 100.toByte() && address.address[1] in 64..127)

    fun isAllowedPublicUrl(raw: String): Boolean {
        return try {
            val uri = URI(raw.trim())
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            val host = uri.host?.lowercase().orEmpty()
            if (host.isBlank() || host == "localhost" || host.endsWith(".local") || host.endsWith(".internal")) return false
            val resolved = InetAddress.getAllByName(host)
            resolved.isNotEmpty() && resolved.none { isPrivateAddress(it) }
        } catch (_: Throwable) {
            false
        }
    }

    /** GET a public HTTPS resource; rejects private hosts and non-https schemes, caps body size and redirects. */
    fun get(rawUrl: String, maxBytes: Int = 1_500_000, accept: String = "application/json", timeoutMs: Int = 12_000): HttpFetch {
        var current = rawUrl.trim()
        repeat(4) { hop ->
            require(isAllowedPublicUrl(current)) { "blocked_public_url" }
            val url = URL(current)
            val conn = url.openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.requestMethod = "GET"
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("Accept", accept)
            conn.setRequestProperty("User-Agent", "AfinaResearch/0.2 (public source verification; local lab)")
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location") ?: error("redirect_without_location")
                conn.disconnect()
                current = URI(current).resolve(location).toString()
                if (hop == 3) error("too_many_redirects")
                return@repeat
            }
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val buffer = ByteArray(8192)
            val out = java.io.ByteArrayOutputStream()
            var total = 0
            stream?.use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) break
                    out.write(buffer, 0, n)
                }
            }
            conn.disconnect()
            val bytes = out.toByteArray()
            return HttpFetch(code, String(bytes, Charsets.UTF_8), current, sha256(bytes))
        }
        error("too_many_redirects")
    }

    fun openAlexSearch(query: String, perPage: Int = 5): Pair<HttpFetch, List<PublicWork>> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://api.openalex.org/works?search=$encoded&per-page=${perPage.coerceIn(1, 10)}"
        val fetched = get(url, maxBytes = 2_500_000)
        if (fetched.status != 200) return fetched to emptyList()
        return fetched to parseOpenAlexWorks(fetched.body)
    }

    fun parseOpenAlexWorks(body: String): List<PublicWork> {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val results = root["results"] as? JsonArray ?: return emptyList()
        return results.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            val id = o.str("id") ?: return@mapNotNull null
            val title = o.str("display_name") ?: o.str("title") ?: return@mapNotNull null
            if (title.isBlank()) return@mapNotNull null
            val doi = o.str("doi").orEmpty().removePrefix("https://doi.org/").removePrefix("http://doi.org/")
            val landing = (o["primary_location"] as? JsonObject)?.str("landing_page_url").orEmpty()
            val url = when {
                doi.isNotBlank() -> "https://doi.org/$doi"
                landing.startsWith("https://") -> landing
                else -> id
            }
            val dateStr = o.str("publication_date").orEmpty()
            val year = (o["publication_year"] as? JsonPrimitive)?.intOrNull
            val publishedAt = parseDateMillis(dateStr, year)
            val authors = (o["authorships"] as? JsonArray)?.mapNotNull { a ->
                ((a as? JsonObject)?.get("author") as? JsonObject)?.str("display_name")
            }.orEmpty().take(4).joinToString(", ")
            val abstractText = rebuildAbstract(o["abstract_inverted_index"] as? JsonObject)
            val citedBy = (o["cited_by_count"] as? JsonPrimitive)?.intOrNull ?: 0
            val retracted = (o["is_retracted"] as? JsonPrimitive)?.booleanOrNull ?: false
            PublicWork(id, title.trim(), url, doi, publishedAt, dateStr.ifBlank { year?.toString().orEmpty() },
                authors, abstractText, citedBy, retracted, sha256Text(o.toString()))
        }
    }

    private fun rebuildAbstract(inv: JsonObject?): String {
        if (inv == null) return ""
        val words = mutableListOf<Pair<Int, String>>()
        for ((word, positions) in inv) {
            val arr = positions as? JsonArray ?: continue
            for (p in arr) {
                val idx = (p as? JsonPrimitive)?.intOrNull ?: continue
                words += idx to word
            }
        }
        return words.sortedBy { it.first }.joinToString(" ") { it.second }.take(900)
    }

    private fun parseDateMillis(date: String, year: Int?): Long {
        if (date.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) {
            return runCatching {
                java.time.LocalDate.parse(date).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
            }.getOrNull() ?: 0L
        }
        if (year != null && year > 0) {
            return runCatching {
                java.time.LocalDate.of(year, 1, 1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
            }.getOrNull() ?: 0L
        }
        return 0L
    }

    fun wikiSearch(query: String, lang: String = "ru", limit: Int = 4): Pair<HttpFetch, List<WikiHit>> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://$lang.wikipedia.org/w/api.php?action=query&list=search&srsearch=$encoded&srlimit=${limit.coerceIn(1, 10)}&format=json&utf8=1"
        val fetched = get(url, maxBytes = 900_000)
        if (fetched.status != 200) return fetched to emptyList()
        return fetched to parseWikiSearch(fetched.body, lang)
    }

    fun parseWikiSearch(body: String, lang: String = "ru"): List<WikiHit> {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val query = root["query"] as? JsonObject ?: return emptyList()
        val arr = query["search"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val title = o.str("title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val snippet = (o.str("snippet").orEmpty())
                .replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
            val ts = o.str("timestamp")?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L
            val urlTitle = URLEncoder.encode(title.replace(' ', '_'), "UTF-8").replace("+", "%20")
            WikiHit(title, "https://$lang.wikipedia.org/wiki/$urlTitle", snippet, ts)
        }
    }

    fun wikiSummary(hit: WikiHit, lang: String = "ru"): Pair<HttpFetch, WikiSummary?> {
        val urlTitle = URLEncoder.encode(hit.title.replace(' ', '_'), "UTF-8").replace("+", "%20")
        val fetched = get("https://$lang.wikipedia.org/api/rest_v1/page/summary/$urlTitle", maxBytes = 700_000)
        if (fetched.status != 200) return fetched to null
        val root = runCatching { json.parseToJsonElement(fetched.body).jsonObject }.getOrNull()
        val extract = root?.str("extract").orEmpty()
        val ts = root?.str("timestamp")?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: hit.timestampMs
        return fetched to WikiSummary(hit.title, extract, ts, fetched.sha256)
    }

    fun wikiWikitext(hit: WikiHit, lang: String = "ru"): Pair<HttpFetch, String> {
        val encoded = URLEncoder.encode(hit.title, "UTF-8")
        val url = "https://$lang.wikipedia.org/w/api.php?action=query&prop=revisions&rvprop=content&rvslots=main&titles=$encoded&format=json&formatversion=2&utf8=1"
        val fetched = get(url, maxBytes = 2_000_000)
        if (fetched.status != 200) return fetched to ""
        val root = runCatching { json.parseToJsonElement(fetched.body).jsonObject }.getOrNull() ?: return fetched to ""
        val pages = root["query"]?.jsonObject?.get("pages") as? JsonArray ?: return fetched to ""
        val page = pages.firstOrNull()?.jsonObject ?: return fetched to ""
        val revs = page["revisions"] as? JsonArray ?: return fetched to ""
        val content = revs.firstOrNull()?.jsonObject?.get("slots")?.jsonObject
            ?.get("main")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()
        return fetched to content
    }

    fun openAlexById(idOrUrl: String, timeoutMs: Int = 12_000): Pair<HttpFetch, PublicWork?> {
        val short = idOrUrl.substringAfterLast('/')
        val fetched = get("https://api.openalex.org/works/$short", maxBytes = 900_000, timeoutMs = timeoutMs)
        if (fetched.status != 200) return fetched to null
        return fetched to parseOpenAlexWorks("""{"results":[${fetched.body}]}""").firstOrNull()
    }

    /** Citation-graph relation verified by OpenAlex: works citing the original, not guessed by title. */
    fun openAlexCiting(idOrUrl: String, perPage: Int = 3): Pair<HttpFetch, List<PublicWork>> {
        val short = idOrUrl.substringAfterLast('/')
        val url = "https://api.openalex.org/works?filter=cites:$short&per-page=${perPage.coerceIn(1, 5)}"
        val fetched = get(url, maxBytes = 1_500_000)
        if (fetched.status != 200) return fetched to emptyList()
        return fetched to parseOpenAlexWorks(fetched.body)
    }

    fun verifyOtherDoi(url: String): Pair<Int, String> {
        if (!isAllowedPublicUrl(url)) return 0 to ""
        return try {
            val fetched = get(url, maxBytes = 80_000, accept = "text/html,application/xhtml+xml")
            fetched.status to fetched.sha256
        } catch (_: Throwable) {
            0 to ""
        }
    }
}

private fun JsonObject.str(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
