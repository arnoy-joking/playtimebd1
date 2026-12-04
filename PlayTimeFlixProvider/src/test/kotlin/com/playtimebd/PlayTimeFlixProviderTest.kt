package com.playtimebd

import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.utils.Qualities
import kotlinx.coroutines.test.runTest
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayTimeFlixProviderTest {

    private val provider = PlayTimeFlixProvider()

    @Test
    fun `extractFilterHtml unwraps AJAX JSON movie_list and parses Movie and Series cards`() {
        val ajaxJson = """
            {
              "movie_list": "<div class=\"product\" title=\"A Bug's Life\"><div class=\"gPoster\" data-rating=\"7.5\"><span class=\"m-quality\">WEBDL-1080p</span><a href=\"/watch/a-bugs-life-1998-movie.html\"><img class=\"img-fluid\" src=\"http://flix.playtimebd.live/uploads/resizer.php?file=video_thumb/1024.jpg&width=208&height=288&action=resize&quality=80\" /></a></div><div class=\"product-title\"><a href=\"/watch/a-bugs-life-1998-movie.html\">A Bug's Life</a></div><div class=\"product-meta\"><a href=\"/year/1998.html\">1998</a><a href=\"/genre/animation.html\">Animation</a></div></div><div class=\"product\" title=\"3rd Rock from the Sun\"><div class=\"gPoster\" data-rating=\"7.8\"><span class=\"m-quality\">139 EPISODES</span><a href=\"/watch/3rd-rock-from-the-sun-1996-tv.html\"><img class=\"img-fluid\" src=\"/uploads/resizer.php?file=video_thumb/7135.jpg&width=208&height=288\" /></a></div><div class=\"product-title\"><a href=\"/watch/3rd-rock-from-the-sun-1996-tv.html\">3rd Rock from the Sun</a></div><div class=\"product-meta\"><a href=\"/year/1996.html\">1996</a></div></div>"
            }
        """.trimIndent()

        val html = PlayTimeFlixProvider.extractFilterHtml(ajaxJson)
        val cards = provider.parseProductCards(html)

        assertEquals(2, cards.size)

        val movie = cards[0]
        assertEquals("A Bug's Life", movie.name)
        assertEquals("http://flix.playtimebd.live/watch/a-bugs-life-1998-movie.html", movie.url)
        assertEquals(TvType.Movie, movie.type)
        assertEquals(SearchQuality.WebRip, movie.quality)
        assertTrue(movie.posterUrl!!.startsWith("http://flix.playtimebd.live/uploads/resizer.php"))

        val series = cards[1]
        assertEquals("3rd Rock from the Sun", series.name)
        assertEquals("http://flix.playtimebd.live/watch/3rd-rock-from-the-sun-1996-tv.html", series.url)
        assertEquals(TvType.TvSeries, series.type)
        // Episode count badge must NOT be misinterpreted as video resolution quality
        assertNull(series.quality)
        assertEquals(
            "http://flix.playtimebd.live/uploads/resizer.php?file=video_thumb/7135.jpg&width=208&height=288",
            series.posterUrl
        )
    }

    @Test
    fun `resolveYear trusts slug year over missing 1970 card year and ignores Live TV`() {
        val searchHtml = """
            <div class="row">
              <div class="product" data-content="<iframe src='https://www.youtube.com/embed/xyz'></iframe>">
                <div class="gPoster" data-rating="6.9">
                  <span class="m-quality">WEBDL-1080p</span>
                  <img class="img-fluid" src="/uploads/video_thumb/20999.jpg" />
                </div>
                <div class="product-title">
                  <a href="/watch/upcoming-hit-2026-movie.html">Upcoming Hit</a>
                </div>
                <div class="product-meta">
                  <a href="/year/1970.html">1970</a>
                </div>
              </div>
              <div class="product">
                <div class="product-title">
                  <a href="/live-tv/sports-hd.html">Sports HD Live</a>
                </div>
              </div>
            </div>
        """.trimIndent()

        val cards = provider.parseProductCards(searchHtml)
        assertEquals(1, cards.size)
        assertEquals("Upcoming Hit", cards[0].name)
        assertEquals(
            2026,
            PlayTimeFlixProvider.resolveYear(cards[0].url, listOf("1970"))
        )
    }

    @Test
    fun `parseDetailDocument parses Movie watch page metadata without leaking navbar or related cards`() = runTest {
        val movieHtml = """
            <!DOCTYPE html>
            <html>
            <head><title>Dhurandhar- playtimebd</title></head>
            <body>
              <nav class="navbar">
                <a href="/genre/horror.html">Horror</a>
                <a href="/country/usa.html">USA</a>
              </nav>
              <div class="watch-container">
                <video id="play" poster="http://flix.playtimebd.live/uploads/poster_image/20902.jpg?v=123" src="blob:http://flix.playtimebd.live/9f8a-blob"></video>
                <div class="movie-info" data-content="<iframe src='https://youtube.com/embed/trailer'></iframe>">
                  <h1>Dhurandhar- playtimebd</h1>
                  <div class="gPoster" data-rating="7.2">
                    <span class="m-quality">WEBDL-1080p</span>
                    <img src="http://flix.playtimebd.live/uploads/video_thumb/20902.jpg?v=123" />
                  </div>
                  <p class="desc">An action-packed espionage thriller following an undercover operative across borders.</p>
                  <p>Genre: <a href="/genre/action.html">Action</a>, <a href="/genre/thriller.html">Thriller</a></p>
                  <p>Release: <a href="/year/2025.html">2025</a></p>
                  <p>Country: <a href="/country/india.html">India</a></p>
                  <div id="actors"><a href="/star/ranveer-singh">Ranveer Singh</a></div>
                  <div id="director"><a href="/star/aditya-dhar">Aditya Dhar</a></div>
                  <div id="writer"><a href="/star/aditya-dhar">Aditya Dhar</a></div>
                </div>
                <div class="related-movies">
                  <div class="product">
                    <div class="product-title"><a href="/watch/other-2020-movie.html">Other Movie</a></div>
                    <div class="product-meta"><a href="/genre/romance.html">Romance</a></div>
                  </div>
                </div>
              </div>
              <script>
                wish_list_add('fav','20902');
              </script>
            </body>
            </html>
        """.trimIndent()

        val url = "http://flix.playtimebd.live/watch/dhurandhar-2025-movie.html"
        val response = provider.parseDetailDocument(movieHtml, url) as MovieLoadResponse

        assertEquals("Dhurandhar", response.name)
        assertEquals(url, response.url)
        assertEquals(url, response.dataUrl)
        assertEquals(2025, response.year)
        assertEquals("http://flix.playtimebd.live/uploads/poster_image/20902.jpg?v=123", response.posterUrl)
        assertEquals(listOf("Action", "Thriller"), response.tags)
        assertFalse(response.tags.orEmpty().contains("Horror"))
        assertFalse(response.tags.orEmpty().contains("Romance"))
        assertTrue(response.plot!!.contains("undercover operative"))
        assertEquals(3, response.actors?.size)
        assertEquals("Ranveer Singh", response.actors?.get(0)?.actor?.name)
        assertEquals("Actor", response.actors?.get(0)?.roleString)
    }

    @Test
    fun `parseDetailDocument groups Series episodes by preceding Season heading and sorts chronologically`() = runTest {
        val seriesHtml = """
            <!DOCTYPE html>
            <html>
            <head><title>3rd Rock from the Sun- playtimebd</title></head>
            <body>
              <div class="series-detail">
                <h1>3rd Rock from the Sun</h1>
                <img src="http://flix.playtimebd.live/uploads/poster_image/7135.jpg?v=1" />
                <p class="description">Four extraterrestrials pose as a human family to observe Earth behavior.</p>
                <a href="/genre/comedy.html">Comedy</a>
                <a href="/year/1996.html">1996</a>

                <div class="seasons-box">
                  <h4>Season 6</h4>
                  <a href="/watch/3rd-rock-from-the-sun-1996-tv.html?key=693fbe25b9531t">1 - Les Liaisons Dickgereuses</a>
                  <a href="/watch/3rd-rock-from-the-sun-1996-tv.html?key=693fbe26e3ed6l">2 - Fear and Loathing in Rutherford</a>

                  <h4>Season 5</h4>
                  <a href="/watch/3rd-rock-from-the-sun-1996-tv.html?key=693fbe059962cN">1 - Episode I: The Baby Menace</a>
                </div>
              </div>
            </body>
            </html>
        """.trimIndent()

        val url = "http://flix.playtimebd.live/watch/3rd-rock-from-the-sun-1996-tv.html"
        val response = provider.parseDetailDocument(seriesHtml, url) as TvSeriesLoadResponse

        assertEquals("3rd Rock from the Sun", response.name)
        assertEquals(1996, response.year)
        assertEquals(3, response.episodes.size)

        // Sorted ascending: Season 5 Ep 1 first, then Season 6 Ep 1, Season 6 Ep 2
        val s5e1 = response.episodes[0]
        assertEquals(5, s5e1.season)
        assertEquals(1, s5e1.episode)
        assertEquals("Episode I: The Baby Menace", s5e1.name)
        assertEquals("http://flix.playtimebd.live/watch/3rd-rock-from-the-sun-1996-tv.html?key=693fbe059962cN", s5e1.data)

        val s6e1 = response.episodes[1]
        assertEquals(6, s6e1.season)
        assertEquals(1, s6e1.episode)
        assertEquals("Les Liaisons Dickgereuses", s6e1.name)
        assertEquals("http://flix.playtimebd.live/watch/3rd-rock-from-the-sun-1996-tv.html?key=693fbe25b9531t", s6e1.data)

        val s6e2 = response.episodes[2]
        assertEquals(6, s6e2.season)
        assertEquals(2, s6e2.episode)
        assertEquals("Fear and Loathing in Rutherford", s6e2.name)
    }

    @Test
    fun `extractMountConfig unescapes HLS URL on port 8083 and resolves relative VTT subtitles`() {
        val watchScriptHtml = """
            <video id="play" src="blob:http://flix.playtimebd.live/00112233"></video>
            <script>
            window.OvooVideojs && window.OvooVideojs.mount({
              "id":"play",
              "source":"http:\/\/flix.playtimebd.live:8083\/download\/bollywood\/2025\/Dhurandhar%20%282025%29\/Dhurandhar%20%282025%29%20WEBDL-1080p.mp4\/playlist.m3u8",
              "subtitles":[{"src":"\/uploads\/subtitles\/20902_19420_6aa3d61f11f4e.vtt","language":"en","label":"English","mimeType":"text\/vtt"}],
              "live":false
            });
            </script>
        """.trimIndent()

        val mount = PlayTimeFlixProvider.extractMountConfig(watchScriptHtml)
        assertNotNull(mount)
        assertEquals(
            "http://flix.playtimebd.live:8083/download/bollywood/2025/Dhurandhar%20%282025%29/Dhurandhar%20%282025%29%20WEBDL-1080p.mp4/playlist.m3u8",
            mount!!.source
        )
        assertEquals(Qualities.P1080.value, PlayTimeFlixProvider.parseStreamQuality(mount.source))
        assertEquals(1, mount.subtitles.size)
        assertEquals(
            "http://flix.playtimebd.live/uploads/subtitles/20902_19420_6aa3d61f11f4e.vtt",
            mount.subtitles[0].url
        )
        assertEquals("English", mount.subtitles[0].lang)
    }

    @Test
    fun `parseQualityFromM3u8Manifest handles ultrawide RESOLUTION headers accurately`() {
        val sampleM3u8 = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="eng t1",AUTOSELECT=YES,LANGUAGE="eng",URI="tracks-t1/mono.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",NAME="hin a1",DEFAULT=YES,AUTOSELECT=YES,LANGUAGE="hin",URI="tracks-a1/mono.m3u8"
            #EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=1580000,BANDWIDTH=1980000,AUDIO="aac",SUBTITLES="subs",RESOLUTION=1280x536,FRAME-RATE=24.000,CODECS="avc1.640028,mp4a.40.2"
            tracks-v1a1/mono.m3u8
        """.trimIndent()

        assertEquals(Qualities.P720.value, PlayTimeFlixProvider.parseQualityFromM3u8Manifest(sampleM3u8))

        val fullHdUltrawide = "#EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x800\ntracks-v1/mono.m3u8"
        assertEquals(Qualities.P1080.value, PlayTimeFlixProvider.parseQualityFromM3u8Manifest(fullHdUltrawide))
    }

    @Test
    fun `parseSeriesEpisodes supports Bootstrap tabs and collapse accordions and episode HLS mount`() {
        val tabbedHtml = """
            <div>
              <ul class="nav nav-tabs">
                <li><a href="#tab-s2">Season 2</a></li>
                <li><a href="#tab-s1">Season 1</a></li>
              </ul>
              <div class="tab-content">
                <div id="tab-s2" class="tab-pane">
                  <a href="/watch/show-2020-tv.html?key=693fbe25b9531a">1 - Season Two Premiere</a>
                </div>
                <div id="tab-s1" class="tab-pane">
                  <a href="/watch/show-2020-tv.html?key=693fbe059962cb">1 - Pilot</a>
                </div>
              </div>
            </div>
        """.trimIndent()

        val doc = Jsoup.parse(tabbedHtml, "http://flix.playtimebd.live/watch/show-2020-tv.html")
        val episodes = provider.parseSeriesEpisodes(doc, "http://flix.playtimebd.live/watch/show-2020-tv.html")
        assertEquals(2, episodes.size)
        assertEquals(1, episodes[0].season)
        assertEquals("Pilot", episodes[0].name)
        assertEquals(2, episodes[1].season)
        assertEquals("Season Two Premiere", episodes[1].name)

        val epMountHtml = """
            <script>
            window.OvooVideojs && window.OvooVideojs.mount({
              "id":"play",
              "source":"http://flix.playtimebd.live:8083/download/tv-series/0-2000/3rd%20Rock%20from%20the%20Sun%20%281996%29/Season%205/3rd%20Rock%20from%20the%20Sun%20%281996%29%20-%205x1.mp4/playlist.m3u8",
              "subtitles":[],
              "live":false
            });
            </script>
        """.trimIndent()
        val epMount = PlayTimeFlixProvider.extractMountConfig(epMountHtml)
        assertNotNull(epMount)
        assertEquals(
            "http://flix.playtimebd.live:8083/download/tv-series/0-2000/3rd%20Rock%20from%20the%20Sun%20%281996%29/Season%205/3rd%20Rock%20from%20the%20Sun%20%281996%29%20-%205x1.mp4/playlist.m3u8",
            epMount!!.source
        )
        assertTrue(epMount.subtitles.isEmpty())
    }
}
