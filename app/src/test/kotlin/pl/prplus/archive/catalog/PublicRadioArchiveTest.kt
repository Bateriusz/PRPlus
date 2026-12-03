package pl.prplus.archive.catalog

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream

class PublicRadioArchiveTest {
    private val clock = Clock.fixed(Instant.parse("2026-05-17T00:00:00Z"), ZoneOffset.UTC)
    private val station = PublicStationDirectory("trojka", "Trójka", listOf(archived))
    private val second = PublicStationDirectory("dwojka", "Dwójka")

    @Test
    fun discoveredUnrelatedProgrammesFollowPublishedPaginationWithStableIds() = runBlocking {
        val source = source(
            station.path to directory(station, "inne-nagrania,707", "Strefa Dread" to 707),
            archived to episodePage(archived, 901, "Rocka klasyka według Wiernika", 11, (1..10).map { row(it) }),
            "$archived?page=2" to episodePage("$archived?page=2", 901, "Rocka klasyka według Wiernika", 11, listOf(row(11))),
            other to episodePage(other, 707, "Strefa Dread", 2, listOf(row(1), row(2, date = "2026-05-17T02:00:00+02:00"))),
            second.path to directory(second, "inna-antena,707", "Strefa Dread" to 707),
            secondProgramme to episodePage(secondProgramme, 707, "Strefa Dread", 1, listOf(row(1, sound = "null"))),
        )
        val first = source.fetch(ArchiveRequest(null, null)) as ArchiveReply.Page
        assertEquals(listOf("trojka", "trojka:707"), first.entries.map { it.id.sourceKey })
        val historicalFirst = source.fetch(ArchiveRequest(first.nextCursor, null)) as ArchiveReply.Page
        assertEquals("Rocka klasyka według Wiernika", historicalFirst.entries.first().title)
        assertEquals("trojka:901:1", historicalFirst.entries[1].id.sourceKey)
        val lastHistorical = source.fetch(ArchiveRequest(historicalFirst.nextCursor, null)) as ArchiveReply.Page
        assertEquals(listOf("trojka:901:11"), lastHistorical.entries.map { it.id.sourceKey })
        val unrelated = source.fetch(ArchiveRequest(lastHistorical.nextCursor, null)) as ArchiveReply.Page
        val episodes = unrelated.entries.filterIsInstance<Episode>()
        assertNotEquals(episodes[0].id, episodes[1].id)
        assertEquals(PublicRadioArchive.resolveMp3(episodes[0]), PublicRadioArchive.resolveMp3(episodes[1]))
        assertEquals("https://static.prsa.pl/$fixtureUuid.mp3", PublicRadioArchive.resolveMp3(episodes[0]).toString())
        assertEquals(BroadcastTime.Local(LocalDateTime.of(2026, 5, 17, 2, 0)), episodes[0].broadcastTime)
        assertTrue(episodes[1].broadcastTime is BroadcastTime.WithOffset)
        val secondDirectory = source.fetch(ArchiveRequest(unrelated.nextCursor, null)) as ArchiveReply.Page
        assertEquals("dwojka:707", secondDirectory.entries.last().id.sourceKey)
        val terminal = source.fetch(ArchiveRequest(secondDirectory.nextCursor, null)) as ArchiveReply.Page
        assertEquals("dwojka:707:1", terminal.entries.single().id.sourceKey)
        assertEquals(ArchiveMedia.Unknown, (terminal.entries.single() as Episode).media)
        assertNull(terminal.nextCursor)
        assertNull(terminal.finalTotals)
        assertTrue(terminal.removals.isEmpty())
    }

    @Test fun optionalSummariesAreScopedPlainTextNeverInferredFromOtherRecordsOrSiteMetadata() {
        val programme = PublicProgrammeLink(901, archived)
        val rows = listOf(
            """{"articleId":1,"title":"One","description":"<p>Krótki   <em>opis</em>.</p>"}""",
            """{"articleId":2,"title":"Two","description":"<script>payload</script>"}""",
            """{"articleId":3,"title":"Three","lead":42,"extra":{"description":"Unrelated"}}""",
            """{"articleId":4,"title":"Four","description":"${'$'}L3"}""",
        )
        val html = stream(archived, """{"antenna":"trojka","categoryId":901,"showName":"Audycja",
            "showDescription":"Opis redakcji.","total":4,"showEpisodes":[${rows.joinToString(",")}]}""",
            links = """<meta name="description" content="Not a programme summary">""")
        val result = PublicCatalogueHtml.episodes(html, station, programme, 1)
        assertEquals("Opis redakcji.", result.description)
        assertEquals(listOf("Krótki opis.", null, null, null), result.episodes.map(Episode::description))
    }

    @Test
    fun resumeRefetchesDirectoryAndDetectsChangedOrderingOrCoverage() = runBlocking {
        val initial = directory(station, "inne-nagrania,707", "Jedna" to 707)
        val directoryChanged = directory(station, "inne-nagrania,707", "Dwie" to 707)
        val pageOne = episodePage(archived, 901, "Archiwum", 12, (1..10).map { row(it) })
        val pageTwoChanged = episodePage("$archived?page=2", 901, "Archiwum", 11, listOf(row(11)))
        val first = source(station.path to initial, archived to pageOne)
        val catalogue = first.fetch(ArchiveRequest(null, null)) as ArchiveReply.Page
        val p1 = first.fetch(ArchiveRequest(catalogue.nextCursor, null)) as ArchiveReply.Page
        val changed = source(station.path to directoryChanged)
        assertEquals(
            ArchiveReply.Rejected(SourceFailure.REVISION_CHANGED), changed.fetch(ArchiveRequest(p1.nextCursor, null)),
        )
        val sameDirectory = source(station.path to initial, "$archived?page=2" to pageTwoChanged)
        assertEquals(
            ArchiveReply.Rejected(SourceFailure.REVISION_CHANGED), sameDirectory.fetch(ArchiveRequest(p1.nextCursor, null)),
        )
        val ignoredPageQuery = source(station.path to initial, "$archived?page=2" to pageOne)
        assertEquals(
            ArchiveReply.Rejected(SourceFailure.INVALID_METADATA),
            ignoredPageQuery.fetch(ArchiveRequest(p1.nextCursor, null)),
        )
    }

    @Test
    fun parserRejectsWrongShapeAndPreservesOptionalMetadataUncertainty() = runBlocking {
        val p = PublicProgrammeLink(901, archived)
        val evilOriginSounds = """["http://static.prsa.pl/$fixtureUuid.mp3","https://other.invalid/$fixtureUuid.mp3",
            "https://static.prsa.pl/$fixtureUuid.mp3?token=not-public","https://static.prsa.pl/../$fixtureUuid.mp3"]
        """.replace("\n", "").trim()
        val html = episodePage(archived, 901, "Archiwum", 1, listOf(row(1, "nieznana", evilOriginSounds)))
        val e = PublicCatalogueHtml.episodes(html, station, p, 1).episodes.single()
        assertEquals(ArchiveMedia.Unavailable(Unavailability.UNSUPPORTED_LOCATOR), e.media)
        assertNull(e.broadcastTime)
        assertNull(e.durationSeconds)
        assertNull(PublicRadioArchive.resolveMp3(e))
        val altered = e.copy(media = ArchiveMedia.Reference("mp3:$fixtureUuid/not-mp3"))
        assertNull(PublicRadioArchive.resolveMp3(altered))
        val malformed = source(station.path to "<html>new schema</html>")
        assertEquals(ArchiveReply.Rejected(SourceFailure.INVALID_METADATA), malformed.fetch(ArchiveRequest(null, null)))
    }

    @Test
    fun transportBoundsRequestsDoesNotFollowRedirectOrFetchMediaAndHonoursRetryAfter() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                    station.path -> MockResponse()
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                        .setHeader("Content-Encoding", "gzip")
                        .setBody(Buffer().write(zip(directory(station, "inne-nagrania,707", "Jedna" to 707).toByteArray())))
                    archived -> MockResponse().setResponseCode(429).setHeader("Retry-After", "90")
                    "$archived?page=2" -> MockResponse().setResponseCode(302).setHeader("Location", "/should-not-follow")
                    other -> MockResponse().setHeader("Content-Type", "audio/mpeg")
                    "$other?page=2" -> MockResponse()
                        .setHeader("Content-Type", "text/html")
                        .setHeader("Content-Encoding", "gzip")
                        .setBody(Buffer().write(zip(ByteArray(2_000_001))))
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val http = loopbackClient(server)
            val source = PublicRadioArchive.withTransport(http, listOf(station), clock)
            val d = source.fetch(ArchiveRequest(null, null)) as ArchiveReply.Page
            assertEquals(
                ArchiveReply.Rejected(SourceFailure.RATE_LIMITED, clock.instant().plusSeconds(90)),
                source.fetch(ArchiveRequest(d.nextCursor, null)),
            )
            val freshTestClient = loopbackClient(server, start = false)
            for (route in listOf("$archived?page=2", other, "$other?page=2", "/any.mp3")) {
                val failure = runCatching { freshTestClient.read(route, clock) }.exceptionOrNull() as PublicCatalogueRejection
                assertEquals(SourceFailure.INVALID_METADATA, failure.failure)
            }
            val expected = listOf(station.path, archived, "$archived?page=2", other, "$other?page=2")
            assertEquals(expected.size, server.requestCount)
            for (path in expected) {
                val received = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                assertEquals(path, received.path)
                assertEquals("GET", received.method)
                assertEquals("gzip", received.getHeader("Accept-Encoding"))
                assertNull(received.getHeader("Cookie"))
                assertNull(received.getHeader("Authorization"))
            }
        }
    }

    @Test
    fun cooperativeCancellationDoesNotWaitForHalfReceivedBody() = runBlocking {
        val started = CountDownLatch(1)
        val calls = AtomicInteger()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (calls.incrementAndGet() > 1) {
                        return MockResponse()
                            .setHeader("Content-Type", "text/html")
                            .setBody(directory(station, "inne-nagrania,707", "Jedna" to 707))
                    }
                    started.countDown()
                    return MockResponse()
                        .setHeader("Content-Type", "text/html")
                        .setBody("a".repeat(16_384))
                        .throttleBody(1_024, 5, TimeUnit.SECONDS)
                }
            }
            val http = loopbackClient(server)
            val source = PublicRadioArchive.withTransport(http, listOf(station), clock)
            val work = async { source.fetch(ArchiveRequest(null, null)) }
            withTimeout(2_000) {
                while (started.count != 0L) delay(10)
            }
            // The first segment is released immediately; the second is stalled.
            delay(250)
            assertFalse(work.isCompleted)
            val beforeCancel = System.nanoTime()
            work.cancel()
            withTimeout(1_500) { work.join() }
            val cancelMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - beforeCancel)
            assertTrue("cancel + join took ${cancelMillis}ms", cancelMillis < 1_500)
            assertTrue(work.isCancelled)
            assertFalse(work.isActive)
            // A new pass on the very same serial source must not wait behind
            // the dead response, nor reuse/copy its partial payload.
            val next = withTimeout(1_500) { source.fetch(ArchiveRequest(null, null)) }
            check(next is ArchiveReply.Page) { "Follow-on replied $next after ${calls.get()} HTTP calls" }
            assertEquals(listOf("trojka", "trojka:707"), next.entries.map { it.id.sourceKey })
            assertEquals(2, calls.get())
        }
    }

    @Test
    fun arbitraryUnlistedProgrammeAndExactEpisodeDoNotNeedDirectoryMembership() = runBlocking {
        val unlisted = "/trojka/audycje/poszukiwane-nagrania,987"
        val episodePath = "$unlisted/odcinek/wybrane-nagranie,$fixtureUuid"
        val stationRoots = listOf(station, second)
        val origin = "https://www.polskieradio.pl"
        val seen = mutableListOf<String>()
        val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { path, _ ->
            seen += path
            when (path) {
                unlisted -> episodePage(unlisted, 987, "Poszukiwane nagrania", 11, (1..10).map { row(it) })
                "$unlisted?page=2" -> episodePage("$unlisted?page=2", 987, "Poszukiwane nagrania", 11, listOf(row(11)))
                episodePath -> stream(
                    episodePath,
                    """{"antenna":"trojka","categoryId":987,"articleId":11,"title":"Nagranie 11",
                        "showTitle":"Poszukiwane nagrania","duration":95,
                        "sounds":["http://static.prsa.pl/$fixtureUuid.mp3"]}""",
                )
                else -> error("Unexpected request: $path")
            }
        }, stationRoots, clock)
        val imported = checkNotNull(PublicCatalogueLink.parse(origin + unlisted.replace(",", "%2C"), stationRoots))
        assertEquals(imported, PublicCatalogueLink.parse("$origin$unlisted?page=31", stationRoots))
        val direct = source.linkSource(imported)
        val first = direct.fetch(ArchiveRequest(null, null)) as ArchiveReply.Page
        assertEquals("trojka:987", first.entries.filterIsInstance<Programme>().single().id.sourceKey)
        val terminal = direct.fetch(ArchiveRequest(first.nextCursor, null)) as ArchiveReply.Page
        val fromListing = terminal.entries.filterIsInstance<Episode>().single()
        assertNull(terminal.nextCursor)

        val exact = checkNotNull(PublicCatalogueLink.parse(origin + episodePath, stationRoots))
        val exactReply = source.linkSource(exact).fetch(ArchiveRequest(null, null)) as ArchiveReply.Page
        val fromDetail = exactReply.entries.filterIsInstance<Episode>().single()
        assertEquals("trojka:987:11", fromDetail.id.sourceKey)
        assertEquals(fromDetail.id, fromListing.id)
        assertEquals(95L, fromDetail.durationSeconds)
        assertEquals(PublicRadioArchive.resolveMp3(fromListing), PublicRadioArchive.resolveMp3(fromDetail))
        assertEquals("https://static.prsa.pl/$fixtureUuid.mp3", PublicRadioArchive.resolveMp3(fromDetail).toString())
        assertEquals(listOf(unlisted, "$unlisted?page=2", episodePath), seen)
        for (bad in listOf(
            "http://www.polskieradio.pl$unlisted", "https://other.invalid$unlisted",
            "https://www.polskieradio.pl@other.invalid$unlisted", "https://www.polskieradio.pl:444$unlisted",
            "$origin$unlisted?token=value", "$origin$unlisted#end", "$origin$unlisted%2F..",
            "$origin$unlisted/../ignored", "$origin/$fixtureUuid.mp3",
        )) assertNull(bad, PublicCatalogueLink.parse(bad, stationRoots))
    }

    @Test
    fun badListingQuarantinedButLaterDiscoveredProgrammeIsFetched() = runBlocking {
        val primary = PublicStationDirectory("trojka", "Trójka")
        val early = "/trojka/audycje/dzialajaca-wczesna,101"
        val bad = "/trojka/audycje/uszkodzona,202"
        val late = "/trojka/audycje/dzialajaca,303"
        val root = stream(primary.path, """{"station":"trojka","data":[
            {"categoryId":101,"name":"Wczesna"},{"categoryId":202,"name":"Niedostępna"},
            {"categoryId":303,"name":"Dostępna"}]}""",
            """<a href="$early">Pierwsza</a><a href="$bad">Druga</a><a href="$late">Trzecia</a>""")
        val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { path, _ ->
            when (path) {
                primary.path -> root
                early -> episodePage(early, 101, "Wczesna", 1, listOf(row(98)))
                bad -> throw PublicCatalogueRejection(SourceFailure.INVALID_METADATA, localListingFailure = true)
                late -> episodePage(late, 303, "Dostępna", 1, listOf(row(99)))
                else -> error("Unexpected request: $path")
            }
        }, listOf(primary), clock)
        val directory = (source.fetch(ArchiveRequest(null, null)) as ArchiveReply.Page)
        val first = source.fetch(ArchiveRequest(directory.nextCursor, null)) as ArchiveReply.Page
        assertEquals("trojka:101:98", first.entries.single().id.sourceKey)
        val gap = source.fetch(ArchiveRequest(first.nextCursor, null)) as ArchiveReply.Page
        assertTrue(gap.skippedListing)
        assertTrue(gap.entries.isEmpty())
        val final = source.fetch(ArchiveRequest(gap.nextCursor, null)) as ArchiveReply.Page
        assertEquals("trojka:303:99", final.entries.single().id.sourceKey)
        assertFalse(final.skippedListing)
        assertNull(final.nextCursor)
    }

    @Test
    fun queueAlreadyWaitingWhenRateLimitArrivesCannotDispatchAnotherCall() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setResponseCode(429).setHeader("Retry-After", "90")
                    .setHeadersDelay(350, TimeUnit.MILLISECONDS),
            )
            server.enqueue(MockResponse().setResponseCode(500))
            val http = loopbackClient(server)
            val first = async { runCatching { http.read(station.path, clock) }.exceptionOrNull() }
            withTimeout(2_000) {
                while (server.requestCount < 1) delay(10)
            }
            val queued = async { runCatching { http.read(archived, clock) }.exceptionOrNull() }
            val failures = listOf(first.await(), queued.await()).map { it as PublicCatalogueRejection }
            assertTrue(failures.all { it.failure == SourceFailure.RATE_LIMITED })
            assertTrue(failures.all { it.retryNotBefore == clock.instant().plusSeconds(90) })
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun unavailableServiceHasOneExplicitRequestAndBoundedTypedRetryDeadline() = runBlocking {
        val samples = listOf(
            "0" to clock.instant(),
            "60" to clock.instant().plusSeconds(60),
            "9999999999999999999999999999999999999" to null,
        )
        MockWebServer().use { server ->
            for ((header, _) in samples) {
                server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", header))
            }
            // Any accidental retry has a finite answer, so the test diagnoses
            // request count/classification rather than waiting for an empty queue.
            server.enqueue(MockResponse().setResponseCode(500))
            val http = loopbackClient(server)
            samples.forEachIndexed { i, (_, expectedRetryAt) ->
                val failure = runCatching { http.read(station.path, clock) }.exceptionOrNull() as PublicCatalogueRejection
                assertEquals(SourceFailure.TEMPORARILY_UNAVAILABLE, failure.failure)
                assertEquals(expectedRetryAt, failure.retryNotBefore)
                assertEquals(i + 1, server.requestCount)
            }
        }
    }

    @Test
    fun missingStationDoesNotPreventLaterDiscoveredStation() = runBlocking {
        val primary = PublicStationDirectory("trojka", "Trójka")
        val fallback = PublicStationDirectory("dwojka", "Dwójka")
        val root = directory(fallback, "inna-antena,707", "Nagrania" to 707)
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody(root))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody(
                episodePage(secondProgramme, 707, "Nagrania", 1, listOf(row(77))),
            ))
            val source = PublicRadioArchive.withTransport(loopbackClient(server), listOf(primary, fallback), clock)
            val gap = source.fetch(ArchiveRequest(null, null)) as ArchiveReply.Page
            assertTrue(gap.skippedListing)
            val found = source.fetch(ArchiveRequest(gap.nextCursor, null)) as ArchiveReply.Page
            assertEquals(listOf("dwojka", "dwojka:707"), found.entries.map { it.id.sourceKey })
            val continuation = source.fetch(ArchiveRequest(found.nextCursor, null)) as ArchiveReply.Page
            assertEquals("dwojka:707:77", continuation.entries.single().id.sourceKey)
            assertNull(continuation.nextCursor)
        }
    }

    @Test
    fun sameMediaOrSeriesIdDoesNotShareADeadRouteCheckpoint() = runBlocking {
        val old = "/trojka/audycje/poszukiwane-nagrania,987"
        val current = "/trojka/audycje/nowy-tytul,987"
        val missing = "$current/odcinek/stary-link,$fixtureUuid"
        val active = "$current/odcinek/dzialajacy-link,$fixtureUuid"
        val sites = listOf(station)
        val origin = "https://www.polskieradio.pl"
        fun parse(path: String) = checkNotNull(PublicCatalogueLink.parse(origin + path, sites))
        assertNotEquals(parse(old).checkpointScope, parse(current).checkpointScope)
        assertNotEquals(parse(missing).checkpointScope, parse(active).checkpointScope)
        assertEquals(parse(current).checkpointScope, parse("$current?page=31").checkpointScope)

        val root = PublicRadioArchive.withTransport(PublicCatalogueTransport { path, _ ->
            when (path) {
                missing -> throw PublicCatalogueRejection(SourceFailure.INVALID_METADATA, localListingFailure = true)
                active -> stream(
                    active,
                    """{"antenna":"trojka","categoryId":987,"articleId":18,"title":"Działające nagranie",
                        "showTitle":"Nagrania","sounds":["http://static.prsa.pl/$fixtureUuid.mp3"]}""",
                )
                else -> error("Unexpected request: $path")
            }
        }, sites, clock)
        assertEquals(
            ArchiveReply.Rejected(SourceFailure.INVALID_METADATA),
            root.linkSource(parse(missing)).fetch(ArchiveRequest(null, null)),
        )
        val page = root.linkSource(parse(active)).fetch(ArchiveRequest(null, null)) as ArchiveReply.Page
        assertEquals("trojka:987:18", page.entries.filterIsInstance<Episode>().single().id.sourceKey)

        val incompatible = PublicRadioArchive.withTransport(PublicCatalogueTransport { path, _ ->
            stream(
                path,
                """{"antenna":"trojka","categoryId":987,"articleId":19,"title":"Nie ten odcinek",
                    "showTitle":"Nagrania","sounds":["https://static.prsa.pl/5d6741dd-bcc5-489d-bf6f-6c228da770b4.mp3"]}""",
            )
        }, sites, clock)
        assertEquals(
            ArchiveReply.Rejected(SourceFailure.INVALID_METADATA),
            incompatible.linkSource(parse(active)).fetch(ArchiveRequest(null, null)),
        )
    }

    private fun loopbackClient(server: MockWebServer, start: Boolean = true): PublicCatalogueHttp {
        if (start) server.start(InetAddress.getByName("127.0.0.1"), 0)
        return PublicCatalogueHttp(URI.create("http://127.0.0.1:${server.port}"), 0)
    }

    private fun zip(bytes: ByteArray): ByteArray = ByteArrayOutputStream().use { output ->
        GZIPOutputStream(output).use { it.write(bytes) }
        output.toByteArray()
    }

    private fun source(vararg documents: Pair<String, String>): PublicRadioArchive {
        val contents = mapOf(*documents)
        return PublicRadioArchive.withTransport(
            PublicCatalogueTransport { path, _ -> contents[path] ?: error("Unexpected request: $path") },
            listOf(station, second), clock,
        )
    }

    private fun directory(station: PublicStationDirectory, slug: String, title: Pair<String, Int>): String = stream(
        station.path,
        """{"station":"${station.id}","data":[{"categoryId":${title.second},"name":${JsonPrimitive(title.first)},
            "hosts":[{"name":"Łukasz","surname":"Wójcik"}]}]}""",
        """<a href="${station.path}/$slug">Audycja</a>""",
    )

    private fun episodePage(
        path: String,
        category: Int,
        title: String,
        total: Int,
        rows: List<String>,
    ): String {
        val stationId = path.split('/')[1]
        return stream(
            path,
            """{"antenna":"$stationId","categoryId":$category,"total":$total,
                "showName":${JsonPrimitive(title)},"showEpisodes":[${rows.joinToString(",")}]}
            """,
            extraRecord = "b:{\"antenna\":\"$stationId\",\"categoryId\":$category,\"showEpisodes\":[],\"loading\":true}\n",
        )
    }

    private fun row(
        id: Int,
        date: String = "2026-05-17T02:00:00",
        sound: String = """["https://static.prsa.pl/$fixtureUuid.mp3"]""",
    ) = """{"articleId":$id,"title":"Nagranie $id","date":${JsonPrimitive(date)},"sounds":$sound}"""

    private fun stream(path: String, payload: String, links: String = "", extraRecord: String = ""): String {
        val parts = path.split('/').joinToString(",") { JsonPrimitive(it).toString() }
        val framedText = "Zażółć!\nwewnętrzna linia"
        val byteLength = framedText.toByteArray(Charsets.UTF_8).size.toString(16)
        val records = "f:T$byteLength,$framedText" + "0:{\"urlParts\":[$parts]}\n" + extraRecord + "a:[\"\$\",\"\$L38\",null,${payload.replace("\n", "")}]\n"
        val split = records.lastIndex / 2
        return """<html><head><script>self.__next_f.push([0])</script></head><body>
            $links<script>self.__next_f.push([1,${JsonPrimitive(records.take(split))}])</script>
            <script>self.__next_f.push([1,${JsonPrimitive(records.substring(split))}])</script></body></html>
        """
    }

    companion object {
        private const val archived = "/trojka/audycje/archiwalny-rock,901"
        private const val other = "/trojka/audycje/inne-nagrania,707"
        private const val secondProgramme = "/dwojka/audycje/inna-antena,707"
        private const val fixtureUuid = "f14f2800-ec58-4223-bae0-dab39be57ac2"
    }
}
