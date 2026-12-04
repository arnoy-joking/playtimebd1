package com.playtimebd

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

class PlayTimeFlixProvider : MainAPI() {
    // Strictly HTTP: HTTPS fails on both flix.playtimebd.live and :8083 HLS host.
    override var mainUrl = "http://flix.playtimebd.live"
    override var name = "PlayTime Flix"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true

    override val mainPage = mainPageOf(
        "filter_movies" to "Latest Movies",
        "filter_tvseries" to "Latest Series",
    )

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        private val SLUG_YEAR_REGEX =
            Regex("""-((?:19|20)\d{2})-(?:movie|tv)\.html""", RegexOption.IGNORE_CASE)
        private val FOUR_DIGIT_YEAR_REGEX = Regex("""\b((?:19|20)\d{2})\b""")
        private val IMDB_TEXT_REGEX =
            Regex("""IMDB\s*:?\s*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
        private val INTERNAL_ID_FAV_REGEX =
            Regex("""wish_list_add\(\s*['"]fav['"]\s*,\s*['"](\d+)['"]\s*\)""")
        private val INTERNAL_ID_PROGRESS_REGEX =
            Regex("""progressKey\s*:\s*["']cfv\.(\d+)["']""")
        private val INTERNAL_ID_IMG_REGEX =
            Regex("""(?:poster_image|video_thumb)/(\d+)\.""")
        private val SEASON_HEADING_REGEX =
            Regex("""^\s*Season\s*(\d+)\b""", RegexOption.IGNORE_CASE)
        private val EPISODE_TITLE_REGEX =
            Regex("""^\s*(?:Ep(?:isode)?\s*)?(\d+)\s*-\s*(.+)$""", RegexOption.IGNORE_CASE)
        private val EPISODE_NUMBER_ONLY_REGEX =
            Regex("""^\s*(?:Ep(?:isode)?\s*)?(\d+)\s*$""", RegexOption.IGNORE_CASE)
        private val MOUNT_SOURCE_FALLBACK_REGEX =
            Regex("""OvooVideojs\.mount\(\{.*?"source"\s*:\s*"(.*?)"""", setOf(RegexOption.DOT_MATCHES_ALL))
        private val MOUNT_SUBTITLES_BLOCK_REGEX =
            Regex("""OvooVideojs\.mount\(\{.*?"subtitles"\s*:\s*\[(.*?)]""", setOf(RegexOption.DOT_MATCHES_ALL))
        private val JSON_OBJECT_REGEX =
            Regex("""\{[^{}]*}""")
        private val HLS_RESOLUTION_REGEX =
            Regex("""RESOLUTION\s*=\s*(\d+)x(\d+)""", RegexOption.IGNORE_CASE)

        internal val jsonMapper by lazy {
            jacksonObjectMapper().apply {
                configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                configure(DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY, true)
                configure(DeserializationFeature.ACCEPT_EMPTY_STRING_AS_NULL_OBJECT, true)
            }
        }

        /**
         * Normalizes relative/escaped URLs against [baseUrl] (properly handling root-relative `/...`,
         * query-relative `?key=...`, and path-relative URLs) and enforces HTTP for
         * `flix.playtimebd.live` (both port 80 and `:8083`), as HTTPS fails on this host.
         */
        internal fun normalizeUrl(raw: String?, baseUrl: String = "http://flix.playtimebd.live"): String? {
            val cleaned = raw
                ?.replace("\\/", "/")
                ?.trim()
                ?.takeIf {
                    it.isNotBlank() &&
                        !it.startsWith("blob:", ignoreCase = true) &&
                        !it.startsWith("javascript:", ignoreCase = true)
                }
                ?: return null

            val cleanBase = baseUrl.trim()
            val origin = Regex("""^(https?://[^/?#]+)""", RegexOption.IGNORE_CASE)
                .find(cleanBase)?.groupValues?.getOrNull(1)
                ?: "http://flix.playtimebd.live"
            val baseWithoutQuery = cleanBase.substringBefore("?").substringBefore("#")

            val resolved = when {
                cleaned.startsWith("http://", ignoreCase = true) ||
                    cleaned.startsWith("https://", ignoreCase = true) -> cleaned
                cleaned.startsWith("//") -> "http:$cleaned"
                cleaned.startsWith("/") -> "$origin$cleaned"
                cleaned.startsWith("?") -> "${baseWithoutQuery.trimEnd('/')}$cleaned"
                else -> {
                    val parentDir = if (baseWithoutQuery == origin || baseWithoutQuery.endsWith("/")) {
                        baseWithoutQuery.trimEnd('/')
                    } else {
                        baseWithoutQuery.substringBeforeLast('/', origin)
                    }
                    "$parentDir/$cleaned"
                }
            }

            return if (resolved.contains("://flix.playtimebd.live", ignoreCase = true) &&
                resolved.startsWith("https://", ignoreCase = true)
            ) {
                "http://" + resolved.substring("https://".length)
            } else {
                resolved
            }
        }

        /**
         * Extracts the release year, trusting the URL slug (`-<year>-movie.html` / `-<year>-tv.html`)
         * over card/page metadata where Ovoo outputs `1970` when a date is unset.
         */
        internal fun resolveYear(url: String, fallbackYearCandidates: Iterable<String> = emptyList()): Int? {
            val slugYear = SLUG_YEAR_REGEX.find(url)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (slugYear != null && slugYear != 1970) {
                return slugYear
            }
            for (candidate in fallbackYearCandidates) {
                val parsed = FOUR_DIGIT_YEAR_REGEX.find(candidate)?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (parsed != null && parsed != 1970) {
                    return parsed
                }
            }
            return slugYear?.takeIf { it != 1970 }
        }

        internal fun isSeriesUrl(url: String): Boolean {
            val path = url.substringBefore("?").substringBefore("#")
            return path.endsWith("-tv.html", ignoreCase = true)
        }

        internal fun isLiveTvUrl(url: String): Boolean {
            val path = url.lowercase()
            return path.contains("/live-tv")
        }

        internal fun cleanPageTitle(raw: String): String {
            return raw
                .replace(Regex("""\s*[-|–]\s*playtimebd.*$""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s+"""), " ")
                .trim()
        }

        internal fun parseSearchQuality(qualityBadge: String?): SearchQuality? {
            val text = qualityBadge?.trim()?.uppercase() ?: return null
            if (text.isBlank() || text.contains("EPISODE")) return null
            return when {
                text.contains("2160") || text.contains("4K") || text.contains("UHD") -> SearchQuality.FourK
                text.contains("BLURAY") || text.contains("BRRIP") || text.contains("BDRIP") -> SearchQuality.BlueRay
                text.contains("WEBDL") || text.contains("WEB-DL") || text.contains("WEBRIP") -> SearchQuality.WebRip
                text.contains("HDCAM") || text.contains("CAMRIP") || text == "CAM" -> SearchQuality.Cam
                text.contains("HDTS") || text.contains("TELESYNC") || text == "TS" -> SearchQuality.HdCam
                text.contains("DVD") -> SearchQuality.DVD
                text.contains("1080") || text.contains("720") || text.contains("HD") -> SearchQuality.HD
                text.contains("480") || text.contains("360") || text.contains("SD") -> SearchQuality.SD
                else -> null
            }
        }

        /**
         * Parses stream resolution quality from URL filename or `.m-quality` badge.
         * Ignores series episode badges like `139 EPISODES`.
         */
        internal fun parseStreamQuality(text: String?): Int? {
            val raw = text?.trim() ?: return null
            if (raw.isBlank() || raw.contains("EPISODE", ignoreCase = true)) return null
            return when {
                Regex("""(?:2160p?|4k|uhd)""", RegexOption.IGNORE_CASE).containsMatchIn(raw) -> Qualities.P2160.value
                Regex("""1440p?""", RegexOption.IGNORE_CASE).containsMatchIn(raw) -> Qualities.P1440.value
                Regex("""1080p?""", RegexOption.IGNORE_CASE).containsMatchIn(raw) -> Qualities.P1080.value
                Regex("""720p?""", RegexOption.IGNORE_CASE).containsMatchIn(raw) -> Qualities.P720.value
                Regex("""480p?""", RegexOption.IGNORE_CASE).containsMatchIn(raw) -> Qualities.P480.value
                Regex("""360p?""", RegexOption.IGNORE_CASE).containsMatchIn(raw) -> Qualities.P360.value
                Regex("""240p?""", RegexOption.IGNORE_CASE).containsMatchIn(raw) -> Qualities.P240.value
                Regex("""144p?""", RegexOption.IGNORE_CASE).containsMatchIn(raw) -> Qualities.P144.value
                else -> null
            }
        }

        /**
         * Maps HLS `#EXT-X-STREAM-INF:...RESOLUTION=WxH` to Cloudstream [Qualities],
         * accounting for ultrawide theatrical aspect ratios (e.g. `1920x800` -> 1080p, `1280x536` -> 720p).
         */
        internal fun parseQualityFromM3u8Manifest(m3u8Text: String?): Int? {
            if (m3u8Text.isNullOrBlank()) return null
            val best = HLS_RESOLUTION_REGEX.findAll(m3u8Text)
                .mapNotNull { m ->
                    val w = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                    val h = m.groupValues[2].toIntOrNull() ?: return@mapNotNull null
                    w to h
                }
                .maxByOrNull { (w, h) -> w * h }
                ?: return null

            val (width, height) = best
            return when {
                width >= 3800 || height >= 2000 -> Qualities.P2160.value
                width >= 2500 || height >= 1350 -> Qualities.P1440.value
                width >= 1900 || height >= 1000 -> Qualities.P1080.value
                width >= 1200 || height >= 700 -> Qualities.P720.value
                width >= 800 || height >= 460 -> Qualities.P480.value
                width >= 600 || height >= 340 -> Qualities.P360.value
                width >= 400 || height >= 220 -> Qualities.P240.value
                else -> Qualities.Unknown.value
            }
        }

        /**
         * Extracts HTML fragment from `/filter_movies/<page>` or `/filter_tvseries/<page>` JSON response:
         * `{"movie_list": "<div class=\"product\">...</div>..."}`
         */
        internal fun extractFilterHtml(responseBody: String): String {
            val trimmed = responseBody.trim()
            if (trimmed.isEmpty()) return ""
            if (trimmed.startsWith("{")) {
                runCatching {
                    val parsed = jsonMapper.readValue(trimmed, FilterAjaxResponse::class.java)
                    if (!parsed.movieList.isNullOrBlank()) {
                        return parsed.movieList
                    }
                }
                runCatching {
                    val tree = jsonMapper.readTree(trimmed)
                    val node = tree.get("movie_list") ?: tree.get("html") ?: tree.get("data")
                    if (node != null && !node.isNull) {
                        return node.asText("")
                    }
                }
                return ""
            }
            return trimmed
        }

        /**
         * Extracts `OvooVideojs.mount({...})` configuration from page HTML/scripts.
         * Never uses `<video src="blob:...">` or YouTube trailer popovers.
         */
        internal fun extractMountConfig(html: String, baseUrl: String = "http://flix.playtimebd.live"): MountConfig? {
            val marker = "OvooVideojs.mount("
            var searchIndex = 0
            while (true) {
                val mountIdx = html.indexOf(marker, searchIndex)
                if (mountIdx < 0) break
                val braceStart = html.indexOf('{', mountIdx + marker.length)
                if (braceStart >= 0) {
                    val jsonObject = extractBalancedJsonObject(html, braceStart)
                    if (jsonObject != null) {
                        val parsed = runCatching {
                            jsonMapper.readValue(jsonObject, MountJsonPayload::class.java)
                        }.getOrNull()
                        val normalizedSource = normalizeUrl(parsed?.source, baseUrl)
                        if (!normalizedSource.isNullOrBlank()) {
                            val subs = parsed?.subtitles.orEmpty().mapNotNull { sub ->
                                val subUrl = normalizeUrl(sub.src, baseUrl) ?: return@mapNotNull null
                                val langLabel = sub.label?.trim()?.takeIf { it.isNotBlank() }
                                    ?: sub.language?.trim()?.takeIf { it.isNotBlank() }
                                    ?: "English"
                                MountSubtitle(
                                    url = subUrl,
                                    lang = langLabel,
                                    languageCode = sub.language?.trim(),
                                )
                            }.distinctBy { it.url }
                            return MountConfig(
                                source = normalizedSource,
                                subtitles = subs,
                                live = parsed?.live ?: false,
                            )
                        }
                    }
                }
                searchIndex = mountIdx + marker.length
            }

            // Regex fallback matching the spec's exact pattern: OvooVideojs\.mount\(\{.*?"source":"(.*?)"
            val fallbackSourceRaw = MOUNT_SOURCE_FALLBACK_REGEX.find(html)?.groupValues?.getOrNull(1)
            val fallbackSource = normalizeUrl(fallbackSourceRaw, baseUrl) ?: return null

            val fallbackSubs = mutableListOf<MountSubtitle>()
            val subsBlock = MOUNT_SUBTITLES_BLOCK_REGEX.find(html)?.groupValues?.getOrNull(1)
            if (!subsBlock.isNullOrBlank()) {
                for (objMatch in JSON_OBJECT_REGEX.findAll(subsBlock)) {
                    runCatching {
                        val sub = jsonMapper.readValue(objMatch.value, MountSubtitlePayload::class.java)
                        val subUrl = normalizeUrl(sub.src, baseUrl)
                        if (!subUrl.isNullOrBlank()) {
                            val langLabel = sub.label?.trim()?.takeIf { it.isNotBlank() }
                                ?: sub.language?.trim()?.takeIf { it.isNotBlank() }
                                ?: "English"
                            fallbackSubs.add(
                                MountSubtitle(
                                    url = subUrl,
                                    lang = langLabel,
                                    languageCode = sub.language?.trim(),
                                )
                            )
                        }
                    }
                }
            }

            return MountConfig(
                source = fallbackSource,
                subtitles = fallbackSubs.distinctBy { it.url },
                live = false,
            )
        }

        private fun extractBalancedJsonObject(text: String, openBraceIndex: Int): String? {
            if (openBraceIndex < 0 || openBraceIndex >= text.length || text[openBraceIndex] != '{') {
                return null
            }
            var depth = 0
            var inString = false
            var quoteChar = '"'
            var escaped = false

            for (i in openBraceIndex until text.length) {
                val ch = text[i]
                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (ch == '\\') {
                        escaped = true
                    } else if (ch == quoteChar) {
                        inString = false
                    }
                    continue
                }
                when (ch) {
                    '"', '\'' -> {
                        inString = true
                        quoteChar = ch
                    }
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return text.substring(openBraceIndex, i + 1)
                        }
                    }
                }
            }
            return null
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    internal data class FilterAjaxResponse(
        @param:JsonProperty("movie_list") val movieList: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    internal data class MountJsonPayload(
        @param:JsonProperty("id") val id: String? = null,
        @param:JsonProperty("source") val source: String? = null,
        @param:JsonProperty("subtitles") val subtitles: List<MountSubtitlePayload>? = null,
        @param:JsonProperty("live") val live: Boolean? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    internal data class MountSubtitlePayload(
        @param:JsonProperty("src") val src: String? = null,
        @param:JsonProperty("language") val language: String? = null,
        @param:JsonProperty("label") val label: String? = null,
        @param:JsonProperty("mimeType") val mimeType: String? = null,
    )

    internal data class MountSubtitle(
        val url: String,
        val lang: String,
        val languageCode: String? = null,
    )

    internal data class MountConfig(
        val source: String,
        val subtitles: List<MountSubtitle>,
        val live: Boolean = false,
    )

    internal data class ParsedEpisodeItem(
        val dataUrl: String,
        val season: Int,
        val episode: Int?,
        val name: String,
    )

    private val defaultHeaders: Map<String, String>
        get() = mapOf(
            "User-Agent" to USER_AGENT,
            "Referer" to "$mainUrl/",
        )

    private val ajaxHeaders: Map<String, String>
        get() = defaultHeaders + mapOf(
            "X-Requested-With" to "XMLHttpRequest",
            "Accept" to "application/json, text/javascript, */*; q=0.01",
        )

    internal fun parseProductCards(html: String): List<SearchResponse> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, mainUrl)
        val seenUrls = LinkedHashSet<String>()
        val results = mutableListOf<SearchResponse>()

        for (card in doc.select(".product")) {
            val parsed = parseProductCard(card) ?: continue
            if (seenUrls.add(parsed.url)) {
                results.add(parsed)
            }
        }
        return results
    }

    internal fun parseProductCard(card: Element): SearchResponse? {
        val rawHref = card.selectFirst(".product-title a[href]")?.attr("href")
            ?: card.selectFirst("a[href*=/watch/]")?.attr("href")
            ?: card.selectFirst(".gPoster a[href], a[href]")?.attr("href")
            ?: return null

        val fullUrl = normalizeUrl(rawHref, mainUrl) ?: return null
        if (isLiveTvUrl(fullUrl)) return null

        val canonicalUrl = fullUrl.substringBefore("?").substringBefore("#")

        val rawTitle = card.selectFirst(".product-title a")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: card.attr("title").trim().takeIf { it.isNotBlank() }
            ?: card.selectFirst(".product-title a")?.attr("title")?.trim()?.takeIf { it.isNotBlank() }
            ?: card.selectFirst("img")?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
            ?: return null

        val title = cleanPageTitle(rawTitle).ifBlank { return null }

        val imgEl = card.selectFirst("img.img-fluid") ?: card.selectFirst(".gPoster img, img")
        val poster = listOfNotNull(
            imgEl?.attr("data-src")?.takeIf { it.isNotBlank() && !it.startsWith("data:") },
            imgEl?.attr("data-original")?.takeIf { it.isNotBlank() && !it.startsWith("data:") },
            imgEl?.attr("src")?.takeIf { it.isNotBlank() && !it.startsWith("data:") },
        ).firstNotNullOfOrNull { normalizeUrl(it, mainUrl) }

        val qualityText = card.selectFirst(".m-quality")?.text()?.trim()

        val ratingText = card.selectFirst(".gPoster[data-rating], [data-rating]")
            ?.attr("data-rating")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: IMDB_TEXT_REGEX.find(card.text())?.groupValues?.getOrNull(1)
        val parsedScore = ratingText?.toDoubleOrNull()?.takeIf { it > 0.0 }?.let { Score.from10(it) }

        val metaYearCandidates = card.select(".product-meta a").map { it.text().trim() }
        val resolvedYear = resolveYear(canonicalUrl, metaYearCandidates)

        return if (isSeriesUrl(canonicalUrl)) {
            newTvSeriesSearchResponse(title, canonicalUrl, TvType.TvSeries) {
                this.posterUrl = poster
                this.year = resolvedYear
                this.score = parsedScore
            }
        } else {
            newMovieSearchResponse(title, canonicalUrl, TvType.Movie) {
                this.posterUrl = poster
                this.year = resolvedYear
                this.score = parsedScore
                this.quality = parseSearchQuality(qualityText)
            }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val safePage = page.coerceAtLeast(1)
        val endpoint = request.data.trim('/')
        val requestUrl = "$mainUrl/$endpoint/$safePage"

        val body = app.get(requestUrl, headers = ajaxHeaders).text
        val fragmentHtml = extractFilterHtml(body)
        val items = parseProductCards(fragmentHtml)

        return newHomePageResponse(
            HomePageList(request.name, items),
            hasNext = items.isNotEmpty(),
        )
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> {
        return search(query)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val html = app.get("$mainUrl/search?q=$encoded", headers = defaultHeaders).text
        return parseProductCards(html)
    }

    override suspend fun search(query: String, page: Int): SearchResponseList {
        if (page > 1) {
            return newSearchResponseList(emptyList(), hasNext = false)
        }
        val items = search(query)
        return newSearchResponseList(items, hasNext = false)
    }

    override suspend fun load(url: String): LoadResponse {
        val normalized = normalizeUrl(url, mainUrl)
            ?: throw ErrorLoadingException("Invalid PlayTime Flix URL: $url")
        if (isLiveTvUrl(normalized)) {
            throw ErrorLoadingException("Live TV is not supported by PlayTime Flix VOD provider")
        }

        val canonicalUrl = normalized.substringBefore("?").substringBefore("#")
        val html = app.get(canonicalUrl, headers = defaultHeaders).text
        return parseDetailDocument(html, canonicalUrl)
    }

    internal suspend fun parseDetailDocument(html: String, canonicalUrl: String): LoadResponse {
        val doc = Jsoup.parse(html, canonicalUrl)

        // Isolate primary detail area: remove site-wide navbars/footers, related `.product` grids,
        // and popover attributes containing YouTube trailer iframes.
        val detailScope = doc.body().clone().apply {
            select("header, nav, .navbar, .dropdown-menu, footer, .footer, #header, #footer, .popover, script, style").remove()
            select(".product").remove()
            select("[data-content]").forEach { it.removeAttr("data-content") }
        }

        val rawTitle = detailScope.selectFirst("h1, .movie-heading, .video-title, .title h1, h2.title")
            ?.text()
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.title().trim()
        val title = cleanPageTitle(rawTitle).ifBlank {
            throw ErrorLoadingException("Could not parse title from $canonicalUrl")
        }

        val internalId = INTERNAL_ID_FAV_REGEX.find(html)?.groupValues?.getOrNull(1)
            ?: INTERNAL_ID_PROGRESS_REGEX.find(html)?.groupValues?.getOrNull(1)
            ?: INTERNAL_ID_IMG_REGEX.find(html)?.groupValues?.getOrNull(1)

        val posterFromImg = detailScope.selectFirst("img[src*=poster_image]")?.attr("src")?.let { normalizeUrl(it, mainUrl) }
            ?: doc.selectFirst("img[src*=poster_image]")?.attr("src")?.let { normalizeUrl(it, mainUrl) }
        val posterFromVideo = doc.selectFirst("video[poster]")?.attr("poster")?.let { normalizeUrl(it, mainUrl) }
        val thumbFromImg = detailScope.selectFirst("img[src*=video_thumb]")?.attr("src")?.let { normalizeUrl(it, mainUrl) }

        val posterUrl = posterFromImg
            ?: posterFromVideo
            ?: thumbFromImg
            ?: internalId?.let { "$mainUrl/uploads/poster_image/$it.jpg" }
        val backdropUrl = posterFromImg ?: posterFromVideo ?: posterUrl

        val yearLinks = detailScope.select("a[href*=/year/]").map { it.text().trim() }
        val resolvedYear = resolveYear(canonicalUrl, yearLinks)

        val genres = detailScope.select("a[href*=/genre/]")
            .map { it.text().trim().trim(',', ' ') }
            .filter { it.isNotBlank() }
            .distinct()

        val countries = detailScope.select("a[href*=/country/]")
            .map { it.text().trim().trim(',', ' ') }
            .filter { it.isNotBlank() }
            .distinct()

        val tags = genres.ifEmpty { countries }

        val actors = parseCastAndCrew(detailScope)

        val ratingText = detailScope.selectFirst("[data-rating]")
            ?.attr("data-rating")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: IMDB_TEXT_REGEX.find(detailScope.text())?.groupValues?.getOrNull(1)
        val parsedScore = ratingText?.toDoubleOrNull()?.takeIf { it > 0.0 }?.let { Score.from10(it) }

        val plot = extractPlot(doc, detailScope, title)

        return if (isSeriesUrl(canonicalUrl)) {
            val parsedEpisodes = parseSeriesEpisodes(doc, canonicalUrl)
            val episodeList: List<Episode> = parsedEpisodes.map { ep ->
                newEpisode(ep.dataUrl) {
                    this.name = ep.name
                    this.season = ep.season
                    this.episode = ep.episode
                }
            }

            newTvSeriesLoadResponse(title, canonicalUrl, TvType.TvSeries, episodeList) {
                this.posterUrl = posterUrl
                this.backgroundPosterUrl = backdropUrl
                this.year = resolvedYear
                this.plot = plot
                this.tags = tags
                this.actors = actors
                this.score = parsedScore
            }
        } else {
            newMovieLoadResponse(title, canonicalUrl, TvType.Movie, canonicalUrl) {
                this.posterUrl = posterUrl
                this.backgroundPosterUrl = backdropUrl
                this.year = resolvedYear
                this.plot = plot
                this.tags = tags
                this.actors = actors
                this.score = parsedScore
            }
        }
    }

    private fun parseCastAndCrew(detailScope: Element): List<ActorData> {
        val results = mutableListOf<ActorData>()
        val seen = HashSet<String>()

        fun collectRoleSection(selector: String, role: String?) {
            for (link in detailScope.select("$selector a[href*=/star/]")) {
                val starName = link.text().trim().trim(',', ' ')
                if (starName.isBlank()) continue
                val key = "${starName.lowercase()}|${role.orEmpty()}"
                if (!seen.add(key)) continue
                val avatar = link.selectFirst("img")?.attr("src")?.let { normalizeUrl(it, mainUrl) }
                results.add(ActorData(Actor(starName, avatar), roleString = role))
            }
        }

        collectRoleSection("#actors", "Actor")
        collectRoleSection("#director", "Director")
        collectRoleSection("#writer", "Writer")

        if (results.isEmpty()) {
            for (link in detailScope.select("a[href*=/star/]")) {
                val starName = link.text().trim().trim(',', ' ')
                if (starName.isBlank()) continue
                val key = "${starName.lowercase()}|"
                if (!seen.add(key)) continue
                val avatar = link.selectFirst("img")?.attr("src")?.let { normalizeUrl(it, mainUrl) }
                results.add(ActorData(Actor(starName, avatar)))
            }
        }

        return results
    }

    private fun extractPlot(doc: Document, detailScope: Element, title: String): String? {
        val metadataPrefixes = listOf(
            "genre:", "genres:", "actor:", "actors:", "cast:", "director:", "writer:",
            "country:", "release:", "duration:", "quality:", "imdb:", "rating:", "views:"
        )

        fun isLikelyPlot(candidate: String?): Boolean {
            val text = candidate?.replace(Regex("""\s+"""), " ")?.trim() ?: return false
            if (text.length < 20) return false
            if (text.equals(title, ignoreCase = true)) return false
            val lower = text.lowercase()
            if (metadataPrefixes.any { lower.startsWith(it) }) return false
            if (lower.contains("all rights reserved") || lower.contains("copyright ©")) return false
            return true
        }

        val explicitSelectors = listOf(
            "[itemprop=description]",
            "#description",
            ".description",
            ".movie-desc",
            ".video-desc",
            ".desc",
            ".plot",
            ".synopsis",
        )
        for (selector in explicitSelectors) {
            val text = detailScope.selectFirst(selector)?.text()?.replace(Regex("""\s+"""), " ")?.trim()
            if (isLikelyPlot(text)) return text
        }

        for (p in detailScope.select("p")) {
            // Skip paragraphs that are predominantly metadata links
            if (p.select("a[href*=/genre/], a[href*=/star/], a[href*=/country/], a[href*=/year/], a[href*=?key=]").isNotEmpty() &&
                p.ownText().trim().length < 25
            ) {
                continue
            }
            val text = p.text().replace(Regex("""\s+"""), " ").trim()
            if (isLikelyPlot(text)) return text
        }

        val metaDesc = doc.selectFirst("meta[property=og:description], meta[name=description]")
            ?.attr("content")
            ?.replace(Regex("""\s+"""), " ")
            ?.trim()
        if (isLikelyPlot(metaDesc)) return metaDesc

        return null
    }

    /**
     * Parses series seasons and episode links from a `-tv.html` watch page.
     * Supports flat headings (`Season 6` followed by `1 - Title` links), Bootstrap collapse panels,
     * and Bootstrap tab panes. Returns episodes sorted ascending by `(season, episode)`.
     */
    internal fun parseSeriesEpisodes(doc: Document, canonicalSeriesUrl: String): List<ParsedEpisodeItem> {
        val body = doc.body()
        val seriesPath = canonicalSeriesUrl.substringAfter("://").substringAfter("/", "")

        // Map Bootstrap tab pane IDs (`<a href="#season-6">Season 6</a>`) if used
        val paneIdToSeason = mutableMapOf<String, Int>()
        for (tabLink in body.select("a[href^=#]")) {
            val paneId = tabLink.attr("href").removePrefix("#").trim()
            if (paneId.isBlank()) continue
            val seasonNum = SEASON_HEADING_REGEX.find(tabLink.text().trim())
                ?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (seasonNum != null) {
                paneIdToSeason[paneId] = seasonNum
            }
        }

        var currentSeason: Int? = null
        val seenEpisodeUrls = LinkedHashSet<String>()
        val collected = mutableListOf<ParsedEpisodeItem>()

        for (el in body.select("*")) {
            // Update currentSeason when encountering a standalone Season N heading/label
            if (el.select("a[href*=?key=]").isEmpty()) {
                val headingText = el.ownText().trim().ifBlank { el.text().trim() }
                val matchedSeason = SEASON_HEADING_REGEX.find(headingText)
                    ?.groupValues?.getOrNull(1)?.toIntOrNull()
                val targetPaneId = if (el.tagName() == "a" && el.attr("href").startsWith("#")) {
                    el.attr("href").removePrefix("#").trim()
                } else {
                    ""
                }
                val isTabToggle = targetPaneId.isNotBlank() && body.getElementById(targetPaneId) != null
                if (matchedSeason != null && !isTabToggle) {
                    currentSeason = matchedSeason
                }
            }

            if (el.tagName() != "a") continue
            val rawHref = el.attr("href").trim()
            if (!rawHref.contains("?key=", ignoreCase = true)) continue

            val fullEpUrl = normalizeUrl(rawHref, canonicalSeriesUrl) ?: continue
            if (isLiveTvUrl(fullEpUrl)) continue

            // Ensure link belongs to a TV episode page (either same series path or `-tv.html?key=`)
            val epPathBeforeQuery = fullEpUrl.substringBefore("?")
            val matchesSeries = epPathBeforeQuery.endsWith("-tv.html", ignoreCase = true) ||
                (seriesPath.isNotBlank() && epPathBeforeQuery.endsWith(seriesPath, ignoreCase = true))
            if (!matchesSeries) continue

            if (!seenEpisodeUrls.add(fullEpUrl)) continue

            // Resolve season: tab pane ancestor (if Bootstrap tabs) -> preceding Season N heading in DOM order -> 1
            val seasonFromPane = el.parents()
                .firstNotNullOfOrNull { parent -> parent.id().takeIf { it.isNotBlank() }?.let { paneIdToSeason[it] } }

            val resolvedSeason = seasonFromPane ?: currentSeason ?: 1

            val linkText = el.text().replace(Regex("""\s+"""), " ").trim()
            val titleMatch = EPISODE_TITLE_REGEX.find(linkText)
            val numOnlyMatch = if (titleMatch == null) EPISODE_NUMBER_ONLY_REGEX.find(linkText) else null

            val epNumber: Int?
            val epName: String
            when {
                titleMatch != null -> {
                    epNumber = titleMatch.groupValues[1].toIntOrNull()
                    epName = titleMatch.groupValues[2].trim().ifBlank { "Episode ${epNumber ?: ""}".trim() }
                }
                numOnlyMatch != null -> {
                    epNumber = numOnlyMatch.groupValues[1].toIntOrNull()
                    epName = "Episode ${epNumber ?: ""}".trim()
                }
                else -> {
                    epNumber = Regex("""^\s*(\d+)""").find(linkText)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    epName = linkText.ifBlank { "Episode" }
                }
            }

            collected.add(
                ParsedEpisodeItem(
                    dataUrl = fullEpUrl,
                    season = resolvedSeason,
                    episode = epNumber,
                    name = epName,
                )
            )
        }

        return collected.withIndex()
            .sortedWith(
                compareBy<IndexedValue<ParsedEpisodeItem>> { it.value.season }
                    .thenBy { it.value.episode ?: Int.MAX_VALUE }
                    .thenBy { it.index }
            )
            .map { it.value }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val targetUrl = normalizeUrl(data, mainUrl) ?: return false
        val html = app.get(targetUrl, headers = defaultHeaders).text
        val doc = Jsoup.parse(html, targetUrl)

        val pageQualityText = doc.select("body :not(.product) .m-quality")
            .firstOrNull()?.text()?.trim()

        val emittedStreams = HashSet<String>()
        val emittedSubtitles = HashSet<String>()

        suspend fun emitMount(mount: MountConfig, serverSuffix: String? = null) {
            for (sub in mount.subtitles) {
                if (emittedSubtitles.add(sub.url)) {
                    subtitleCallback(newSubtitleFile(lang = sub.lang, url = sub.url))
                }
            }

            if (!emittedStreams.add(mount.source)) return

            val resolvedQuality = parseStreamQuality(mount.source)
                ?: parseStreamQuality(pageQualityText)
                ?: runCatching {
                    val m3u8Manifest = app.get(mount.source, headers = defaultHeaders).text
                    parseQualityFromM3u8Manifest(m3u8Manifest)
                }.getOrNull()
                ?: Qualities.P1080.value

            val displayName = if (serverSuffix.isNullOrBlank()) {
                name
            } else {
                "$name ($serverSuffix)"
            }

            callback(
                newExtractorLink(
                    source = name,
                    name = displayName,
                    url = mount.source,
                    type = ExtractorLinkType.M3U8,
                ) {
                    this.referer = "$mainUrl/"
                    this.quality = resolvedQuality
                    this.headers = mapOf(
                        "Referer" to "$mainUrl/",
                        "User-Agent" to USER_AGENT,
                    )
                }
            )
        }

        val primaryMount = extractMountConfig(html, mainUrl)
        if (primaryMount != null) {
            emitMount(primaryMount)
        }

        // For movies without `?key=`: Server#1 (`?key=...`) points to the same file as the default mount.
        // Only fetch `?key=` server links if the default mount was missing OR if multiple servers exist.
        if (!isSeriesUrl(targetUrl) && !targetUrl.contains("?key=", ignoreCase = true)) {
            val serverLinks = doc.select("a[href*=-movie.html?key=]")
                .mapNotNull { el ->
                    val href = normalizeUrl(el.attr("href"), targetUrl) ?: return@mapNotNull null
                    href to el.text().trim()
                }
                .distinctBy { it.first }

            val shouldProbeServers = primaryMount == null || serverLinks.size > 1
            if (shouldProbeServers) {
                for ((idx, pair) in serverLinks.withIndex()) {
                    // Skip Server#1 if primary mount already succeeded (it's the identical source)
                    if (primaryMount != null && idx == 0) continue
                    val (serverUrl, label) = pair
                    runCatching {
                        val serverHtml = app.get(serverUrl, headers = defaultHeaders).text
                        val serverMount = extractMountConfig(serverHtml, mainUrl)
                        if (serverMount != null) {
                            emitMount(serverMount, label.ifBlank { "Server#${idx + 1}" })
                        }
                    }
                }
            }
        }

        return emittedStreams.isNotEmpty()
    }
}
