package pl.prplus.archive.catalog

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ArchiveRepositoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val namespace = ArchiveNamespace("synthetic")
    private fun id(key: String) = ArchiveId(namespace, key)

    private val third = Station(id("third"), "Trójka")
    private val fourth = Station(id("fourth"), "Czwórka")
    private val first = Station(id("first"), "Jedynka")
    // Store only this canonical title. Spelling and abbreviation variants are queries.
    private val wiernik = Programme(id("wiernik"), third.id, "Rocka klasyka według Wiernika", listOf("Marek Wiernik"))
    private val thirdDread = Programme(id("third-dread"), third.id, "Strefa Dread")
    private val fourthDread = Programme(id("fourth-dread"), fourth.id, "Strefa Dread")
    private val unrelated = Programme(id("unrelated"), first.id, "Poranna orbita", listOf("Łucja Żak"))
    private val itemPart1 = Episode(
        id("wiernik-1"), wiernik.id, "Nocne granie", listOf("Marek Wiernik"),
        BroadcastTime.Local(LocalDateTime.parse("2024-04-05T22:17")),
        durationSeconds = 301, part = BroadcastPart(id("broadcast"), 1),
        media = ArchiveMedia.Reference("fixture:asset-one"),
        provenance = ArchiveProvenance("fixture:catalogue", "fixture:artwork"),
    )
    private val itemPart2 = Episode(
        id("wiernik-2"), wiernik.id, "Wieczorne granie",
        broadcastTime = BroadcastTime.WithOffset(OffsetDateTime.parse("2024-04-05T23:07+02:00")),
        part = BroadcastPart(id("broadcast"), 2),
    )
    private val obsolete = Episode(id("old-episode"), unrelated.id, "Powtórka orbitalna")
    private val inventory = listOf(
        third, fourth, first, wiernik, thirdDread, fourthDread, unrelated, itemPart1, itemPart2, obsolete,
    )
    private val inventoryCounts = ArchiveCounts(3, 4, 3)

    @Test
    fun programmeSearchFiltersKindAndNamespaceBeforeLimit() = runBlocking {
        ArchiveRepository(context, null).use { repo ->
            val left = Programme(id("left"), third.id, "Zeta wspólna", listOf("Łucja Żak"))
            val right = Programme(id("right"), fourth.id, "Zulu wspólna")
            val manyEpisodes = (1..120).map { n ->
                Episode(id("crowd-$n"), left.id, "AAA wspólna $n")
            }
            val entries = listOf(third, fourth, left, right) + manyEpisodes
            val seeded = FakeSource {
                ArchiveReply.Page("programme-only-search", entries, null, ArchiveCounts(2, 2, 120))
            }
            assertNull(repo.synchronize(seeded).failure)
            assertTrue(repo.search("wspolna", 50).all { it is Episode })
            assertEquals(listOf(left, right), repo.searchProgrammes(namespace, "wspolna", 50))
            assertEquals(listOf(left), repo.searchProgrammes(namespace, "lucja zak"))
            assertTrue(repo.searchProgrammes(namespace, "AAA").isEmpty())
            assertTrue(repo.searchProgrammes(ArchiveNamespace("different"), "wspolna").isEmpty())
            assertEquals(listOf(left), repo.searchProgrammes(namespace, "wspolna", 1))
        }
        Unit
    }

    @Test
    fun resumesAfterCloseAndSearchesAcrossPagesAndStationsWithoutAliasRows() = runBlocking {
        val name = "prp4-fixture-${UUID.randomUUID()}.db"
        val source = FakeSource { request ->
            when (request.cursor) {
                null -> ArchiveReply.Page("revision-one", listOf(itemPart1, wiernik, third), "page-two")
                else -> ArchiveReply.Rejected(SourceFailure.OFFLINE)
            }
        }
        try {
            ArchiveRepository(context, name).use { repo ->
                assertEquals(IndexCoverage.UNINDEXED, repo.status(namespace).coverage)
                val firstPass = repo.synchronize(source)
                assertEquals(SourceFailure.OFFLINE, firstPass.failure)
                assertEquals(IndexCoverage.PARTIAL, firstPass.coverage)
                assertEquals("page-two", firstPass.checkpoint)
                assertEquals(null, firstPass.lastCompleteRevision)
                assertEquals(ArchiveCounts(1, 1, 1), firstPass.counts)
                assertEquals(listOf(wiernik), repo.search("ROCKA KLASYKA WG WIERNIKA"))
                assertEquals(listOf(wiernik), repo.search("rocka klasyka wedlug wiernika"))
                assertTrue(repo.search("poranna orbita").isEmpty())
            }
            ArchiveRepository(context, name).use { repo ->
                // The resumed adapter expects the opaque checkpoint rather than replaying the root.
                val tail = FakeSource { request ->
                    assertEquals(ArchiveRequest("page-two", null), request)
                    ArchiveReply.Page("revision-one", inventory, null, inventoryCounts)
                }
                val result = repo.synchronize(tail)
                assertEquals(IndexCoverage.COMPLETE, result.coverage)
                assertEquals(inventoryCounts, result.counts)
                assertEquals(2L, result.committedPages)
                assertEquals("revision-one", result.lastCompleteRevision)
                assertNotNull(result.lastCompleteAt)
                assertNull(result.checkpoint)
                assertEquals(1, tail.requests.size)
                assertEquals(listOf(wiernik), repo.search("rocka klasyka wg wiernika"))
                assertEquals(listOf(wiernik), repo.search("rocka klasyka wedlug wiernika"))
                assertEquals(
                    setOf(thirdDread.id, fourthDread.id),
                    repo.search("strefa dread").filterIsInstance<Programme>().map { it.id }.toSet(),
                )
                assertEquals(listOf(unrelated), repo.search("poranna orb"))
                assertEquals(listOf(unrelated), repo.search("lucja zak"))
                assertEquals(setOf(itemPart1, itemPart2), repo.search("2024-04-05").toSet())
                assertEquals(
                    setOf(itemPart1, itemPart2),
                    repo.entries(namespace, EntryKind.EPISODE, wiernik.key).toSet(),
                )
                val parts = repo.search("granie").filterIsInstance<Episode>()
                assertEquals(listOf(1, 2), parts.mapNotNull { it.part?.number }.sorted())
                assertEquals(listOf(itemPart1.part?.group), parts.map { it.part?.group }.distinct())
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }

    @Test
    fun incrementalTombstonesWaitForValidCompletionAndUpdateTheSearchIndex() = runBlocking {
        ArchiveRepository(context, null).use { repo ->
            repo.seed()
            val changed = itemPart1.copy(
                title = "Łódź za dnia",
                media = ArchiveMedia.Unavailable(Unavailability.WITHDRAWN),
            )
            val delta = FakeSource { request ->
                assertEquals("base", request.revisionAfter)
                if (request.cursor == null) ArchiveReply.Page(
                    "delta", listOf(changed), "continue", removals = setOf(unrelated.key, obsolete.key),
                ) else ArchiveReply.Rejected(SourceFailure.OFFLINE)
            }
            val partial = repo.synchronize(delta, RefreshMode.INCREMENTAL)
            assertEquals(IndexCoverage.PARTIAL, partial.coverage)
            assertEquals("base", partial.lastCompleteRevision)
            assertEquals("continue", partial.checkpoint)
            assertEquals(listOf(obsolete), repo.search("powtorka orbitalna"))
            assertTrue(repo.search("nocne granie").isEmpty())
            assertEquals(listOf(changed), repo.search("lodz"))
            val tail = FakeSource { request ->
                assertEquals(ArchiveRequest("continue", "base"), request)
                ArchiveReply.Page("delta", emptyList(), null, ArchiveCounts(3, 3, 2))
            }
            val complete = repo.synchronize(tail, RefreshMode.INCREMENTAL)
            assertEquals(IndexCoverage.COMPLETE, complete.coverage)
            assertEquals(ArchiveCounts(3, 3, 2), complete.counts)
            assertEquals("delta", complete.lastCompleteRevision)
            assertTrue(repo.search("powtorka").isEmpty())
            assertTrue(repo.search("poranna orbita").isEmpty())
            assertEquals(listOf(changed), repo.search("Łódź"))
        }
        Unit
    }

    @Test
    fun incompatibleRevisionAndCoverageMismatchNeverPruneExistingRecords() = runBlocking {
        ArchiveRepository(context, null).use { repo ->
            repo.seed()
            val invalid = FakeSource { request ->
                if (request.cursor == null) ArchiveReply.Page("new", listOf(third, wiernik), "tail")
                else ArchiveReply.Page("changed", listOf(itemPart1), null, ArchiveCounts(1, 1, 1))
            }
            val rejected = repo.synchronize(invalid)
            assertEquals(SourceFailure.REVISION_CHANGED, rejected.failure)
            assertEquals(IndexCoverage.PARTIAL, rejected.coverage)
            assertEquals("base", rejected.lastCompleteRevision)
            assertEquals(inventoryCounts, rejected.counts)
            assertEquals(listOf(unrelated), repo.search("poranna orbita"))
            assertEquals(SourceFailure.REVISION_CHANGED, repo.synchronize(invalid).failure)
            assertEquals(2, invalid.requests.size) // terminal failure is not silently retried
            val badTotals = FakeSource {
                ArchiveReply.Page("restart", listOf(third, wiernik), null, ArchiveCounts(2, 1, 0))
            }
            assertEquals(SourceFailure.COVERAGE_MISMATCH, repo.synchronize(badTotals, restart = true).failure)
            assertEquals(inventoryCounts, repo.status(namespace).counts)
            val authoritative = FakeSource {
                ArchiveReply.Page("reconciled", listOf(third, wiernik, itemPart2), null, ArchiveCounts(1, 1, 1))
            }
            val complete = repo.synchronize(authoritative, restart = true)
            assertEquals(IndexCoverage.COMPLETE, complete.coverage)
            assertEquals(ArchiveCounts(1, 1, 1), complete.counts)
            assertTrue(repo.search("strefa dread").isEmpty())
            assertTrue(repo.search("powtorka").isEmpty())
            assertEquals(listOf(itemPart2), repo.search("2024-04-05"))
        }
        Unit
    }

    @Test
    fun cancellationIsNotSourceFailureAndDoesNotAdvanceTheCheckpoint() = runBlocking {
        ArchiveRepository(context, null).use { repo ->
            val secondStarted = CompletableDeferred<Unit>()
            val source = FakeSource { request ->
                if (request.cursor == null) {
                    ArchiveReply.Page("cancel-test", listOf(third, wiernik), "second")
                } else {
                    secondStarted.complete(Unit)
                    awaitCancellation()
                }
            }
            val attempt = async { repo.synchronize(source) }
            withTimeout(10_000) { secondStarted.await() }
            attempt.cancelAndJoin()
            val status = repo.status(namespace)
            assertEquals(IndexCoverage.PARTIAL, status.coverage)
            assertEquals("second", status.checkpoint)
            assertEquals(1L, status.committedPages)
            assertNull(status.failure)
            val result = repo.synchronize(FakeSource {
                ArchiveReply.Page("cancel-test", listOf(itemPart1), null, ArchiveCounts(1, 1, 1))
            })
            assertEquals(IndexCoverage.COMPLETE, result.coverage)
            assertEquals(listOf(itemPart1), repo.search("nocne granie"))
        }
        Unit
    }

    @Test
    fun cooldownAndCursorCyclesArePersistedWithoutUnboundedFetches() = runBlocking {
        val clock = TestClock(Instant.parse("2026-01-01T12:00:00Z"))
        ArchiveRepository(context, null, clock).use { repo ->
            val retry = clock.instant().plusSeconds(120)
            val limited = FakeSource { ArchiveReply.Rejected(SourceFailure.RATE_LIMITED, retry) }
            val throttled = repo.synchronize(limited)
            assertEquals(retry, throttled.retryNotBefore)
            assertEquals(IndexCoverage.UNINDEXED, throttled.coverage)
            assertEquals(SourceFailure.RATE_LIMITED, repo.synchronize(limited).failure)
            assertEquals(1, limited.requests.size)
            clock.time = retry
            val cycle = FakeSource { request ->
                if (request.cursor == null) ArchiveReply.Page("loop", listOf(third, wiernik), "loop")
                else ArchiveReply.Page("loop", listOf(unrelated), "loop")
            }
            assertEquals("loop", repo.synchronize(cycle, maxPages = 1).checkpoint)
            val rejected = repo.synchronize(cycle)
            assertEquals(SourceFailure.CURSOR_CYCLE, rejected.failure)
            assertEquals(1L, rejected.committedPages)
            assertEquals(ArchiveCounts(1, 1, 0), rejected.counts)
            assertTrue(repo.search("poranna").isEmpty())
            assertEquals(2, cycle.requests.size)
        }
        Unit
    }

    @Test
    fun malformedCrossNamespaceAndDanglingRecordsDoNotCommit() = runBlocking {
        ArchiveRepository(context, null).use { repo ->
            val other = ArchiveNamespace("other")
            val invalid = Programme(id("bad"), ArchiveId(other, "foreign"), "Invalid")
            val crossNamespace = repo.synchronize(FakeSource {
                ArchiveReply.Page("invalid", listOf(third, invalid), "tail")
            })
            assertEquals(SourceFailure.INVALID_METADATA, crossNamespace.failure)
            assertEquals(ArchiveCounts(0, 0, 0), crossNamespace.counts)
            val dangling = repo.synchronize(FakeSource {
                ArchiveReply.Page("orphan", listOf(wiernik), null, ArchiveCounts(0, 1, 0))
            }, restart = true)
            assertEquals(SourceFailure.INVALID_METADATA, dangling.failure)
            assertEquals(IndexCoverage.UNINDEXED, dangling.coverage)
            assertTrue(repo.search("rocka").isEmpty())
        }
        Unit
    }

    @Test
    fun equalUpstreamKeysStaySeparateAcrossNamespacesAndEmptyCoverageIsKnown() = runBlocking {
        ArchiveRepository(context, null).use { repo ->
            val other = ArchiveNamespace("second-fixture")
            val mirroredStation = third.copy(id = ArchiveId(other, third.id.sourceKey))
            val mirroredProgramme = wiernik.copy(
                id = ArchiveId(other, wiernik.id.sourceKey), station = mirroredStation.id,
            )
            repo.seed()
            val source = object : ArchiveSource {
                override val namespace = other
                override suspend fun fetch(request: ArchiveRequest): ArchiveReply =
                    ArchiveReply.Page("other-full", listOf(mirroredProgramme, mirroredStation), null, ArchiveCounts(1, 1, 0))
            }
            assertEquals(IndexCoverage.COMPLETE, repo.synchronize(source).coverage)
            assertEquals(setOf(wiernik, mirroredProgramme), repo.search("rocka klasyka wg wiernika").toSet())
            val empty = ArchiveCounts(0, 0, 0)
            val pruned = repo.synchronize(FakeSource { ArchiveReply.Page("now-empty", emptyList(), null, empty) })
            assertEquals(IndexCoverage.COMPLETE, pruned.coverage)
            assertEquals(empty, pruned.counts)
            assertEquals(listOf(mirroredProgramme), repo.search("rocka klasyka wedlug wiernika"))
            val staleEmpty = repo.synchronize(FakeSource { ArchiveReply.Rejected(SourceFailure.OFFLINE) })
            assertEquals(IndexCoverage.PARTIAL, staleEmpty.coverage)
            assertEquals("now-empty", staleEmpty.lastCompleteRevision)
            assertEquals(empty, staleEmpty.counts)
        }
        Unit
    }

    @Test
    fun matchingTotalsDoNotAuthorizeImplicitDescendantDeletion() = runBlocking {
        ArchiveRepository(context, null).use { repo ->
            repo.seed()
            val requested = FakeSource { request ->
                if (request.cursor == null) ArchiveReply.Page(
                    "delta", emptyList(), "tail", removals = setOf(unrelated.key),
                )
                else ArchiveReply.Page("delta", emptyList(), null, ArchiveCounts(3, 3, 2))
            }
            val rejected = repo.synchronize(requested, RefreshMode.INCREMENTAL)
            assertEquals(SourceFailure.INVALID_METADATA, rejected.failure)
            assertEquals(IndexCoverage.PARTIAL, rejected.coverage)
            assertEquals("base", rejected.lastCompleteRevision)
            assertEquals("tail", rejected.checkpoint)
            assertEquals(inventoryCounts, rejected.counts)
            assertEquals(listOf(unrelated), repo.search("poranna orbita"))
            assertEquals(listOf(obsolete), repo.search("powtorka orbitalna"))
        }
        Unit
    }

    @Test
    fun fullAndPartialDatesUseCalendarAtomsAndCombineWithFreeText() = runBlocking {
        ArchiveRepository(context, null).use { repo ->
            val swapped = Episode(
                id("swapped"), wiernik.id, "Nocne majowe",
                broadcastTime = BroadcastTime.Local(LocalDateTime.parse("2024-05-04T10:00")),
            )
            val repeated = Episode(
                id("repeated"), wiernik.id, "Nocne kwietniowe",
                broadcastTime = BroadcastTime.Local(LocalDateTime.parse("2024-04-04T09:00")),
            )
            val result = repo.synchronize(FakeSource {
                ArchiveReply.Page(
                    "calendar", listOf(third, wiernik, itemPart1, itemPart2, swapped, repeated),
                    null, ArchiveCounts(1, 1, 4),
                )
            })
            assertEquals(IndexCoverage.COMPLETE, result.coverage)
            assertEquals(setOf(itemPart1, itemPart2), repo.search("2024-04-05").toSet())
            assertEquals(listOf(repeated), repo.search("2024-04-04"))
            assertEquals(listOf(swapped), repo.search("2024-05-04"))
            assertEquals(setOf(itemPart1, itemPart2, repeated), repo.search("2024-04").toSet())
            assertEquals(listOf(itemPart1), repo.search("nocne 2024-04-05"))
            assertTrue(repo.search("granie 2024-04-31").isEmpty())
            assertEquals(setOf(itemPart1, itemPart2, repeated, swapped), repo.search("2024").toSet())
        }
        Unit
    }

    @Test
    fun cooldownDefersExplicitFullRestartWithoutLosingIncrementalCheckpoint() = runBlocking {
        val clock = TestClock(Instant.parse("2026-01-01T12:00:00Z"))
        ArchiveRepository(context, null, clock).use { repo ->
            repo.seed()
            val expires = clock.instant().plusSeconds(120)
            val delta = FakeSource { request ->
                if (request.cursor == null) ArchiveReply.Page("delta", emptyList(), "retry-tail")
                else ArchiveReply.Rejected(SourceFailure.RATE_LIMITED, expires)
            }
            val rateLimited = repo.synchronize(delta, RefreshMode.INCREMENTAL)
            assertEquals("retry-tail", rateLimited.checkpoint)
            assertEquals(expires, rateLimited.retryNotBefore)
            val full = FakeSource { request ->
                assertEquals(ArchiveRequest(null, null), request)
                ArchiveReply.Page("refreshed", inventory, null, inventoryCounts)
            }
            // Expiry crosses between evaluations. This attempt must not use
            // the old delta cursor when it was asked to restart a full import.
            clock.time = expires.minusMillis(1)
            clock.advanceAfterNextRead = expires
            val deferredRestart = repo.synchronize(full, RefreshMode.FULL, restart = true)
            assertEquals(rateLimited, deferredRestart)
            assertTrue(full.requests.isEmpty())
            assertEquals(expires, clock.time)
            val restarted = repo.synchronize(full, RefreshMode.FULL, restart = true)
            assertEquals(1, full.requests.size)
            assertEquals(IndexCoverage.COMPLETE, restarted.coverage)
            assertEquals("refreshed", restarted.lastCompleteRevision)
        }
        Unit
    }

    @Test
    fun observationalListingsResumeButNeverPruneOrCertifyCompleteness() = runBlocking {
        val name = "prp4-public-fixture-${UUID.randomUUID()}.db"
        try {
            ArchiveRepository(context, name).use { repo ->
                // An existing entry may disappear from a public directory without
                // certifying a deletion. Its FTS record must survive the next traversal.
                repo.seed()
                val first = FakeSource {
                    ArchiveReply.Page("public-plan", listOf(third, wiernik), "public-tail")
                }
                val middle = repo.synchronize(first, RefreshMode.OBSERVATIONAL, maxPages = 1)
                assertEquals(IndexCoverage.PARTIAL, middle.coverage)
                assertEquals("public-tail", middle.checkpoint)
                assertNull(middle.lastCompleteRevision)
            }
            ArchiveRepository(context, name).use { repo ->
                val tail = FakeSource {
                    assertEquals(ArchiveRequest("public-tail", null), it)
                    ArchiveReply.Page("public-plan", listOf(itemPart1), null)
                }
                val terminal = repo.synchronize(tail, RefreshMode.OBSERVATIONAL)
                assertEquals(IndexCoverage.PARTIAL, terminal.coverage)
                assertEquals(inventoryCounts, terminal.counts)
                assertEquals(2L, terminal.committedPages)
                assertNull(terminal.checkpoint)
                assertNull(terminal.lastCompleteAt)
                assertEquals(listOf(obsolete), repo.search("powtorka orbitalna"))
                assertEquals(listOf(wiernik), repo.search("ROCKA KLASYKA WG WIERNIKA"))

                val fabricated = FakeSource {
                    ArchiveReply.Page("public-plan", emptyList(), null, inventoryCounts)
                }
                val invalid = repo.synchronize(fabricated, RefreshMode.OBSERVATIONAL)
                assertEquals(SourceFailure.INVALID_METADATA, invalid.failure)
                assertEquals(inventoryCounts, invalid.counts)

                val fabricatedRemoval = FakeSource {
                    ArchiveReply.Page("public-plan", emptyList(), null, removals = setOf(obsolete.key))
                }
                val blockedRemoval = repo.synchronize(fabricatedRemoval, RefreshMode.OBSERVATIONAL, restart = true)
                assertEquals(SourceFailure.INVALID_METADATA, blockedRemoval.failure)
                assertEquals(listOf(obsolete), repo.search("powtorka orbitalna"))
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }

    @Test
    fun scopedLinkDoesNotResetDirectoryOrLoseFreshnessAcrossProcessRestart() = runBlocking {
        val name = "prp4-scopes-${UUID.randomUUID()}.db"
        val moment = Instant.parse("2026-01-01T00:00:00Z")
        val clock = TestClock(moment)
        val imported = object : ScopedObservation {
            override val namespace = this@ArchiveRepositoryTest.namespace
            override val checkpointScope = "programme:trojka:777"
            override suspend fun fetch(request: ArchiveRequest): ArchiveReply =
                if (request.cursor == null) {
                    ArchiveReply.Page("public-plan", listOf(first, unrelated), "direct-tail")
                } else {
                    assertEquals("direct-tail", request.cursor)
                    ArchiveReply.Page("public-plan", listOf(obsolete), null)
                }
        }
        try {
            ArchiveRepository(context, name, clock).use { repo ->
                val directory = FakeSource {
                    ArchiveReply.Page("public-plan", listOf(third, wiernik), "directory-tail")
                }
                val firstPass = repo.synchronize(directory, RefreshMode.OBSERVATIONAL, maxPages = 1)
                assertEquals(moment, firstPass.lastObservedAt)
                clock.time = moment.plusSeconds(3)
                val linked = repo.synchronize(imported, RefreshMode.OBSERVATIONAL, maxPages = 1)
                assertEquals("direct-tail", linked.checkpoint)
                assertEquals(clock.time, linked.lastObservedAt)
                assertEquals("directory-tail", repo.status(namespace).checkpoint)
                assertEquals(clock.time, repo.status(namespace).lastObservedAt)
            }
            ArchiveRepository(context, name, clock).use { repo ->
                val direct = repo.synchronize(imported, RefreshMode.OBSERVATIONAL)
                assertNull(direct.checkpoint)
                assertEquals(2L, direct.committedPages)
                assertEquals(IndexCoverage.PARTIAL, direct.coverage)
                assertEquals(clock.time, direct.lastObservedAt)
                assertEquals(listOf(obsolete), repo.search("powtorka orbitalna"))
                assertEquals("directory-tail", repo.status(namespace).checkpoint)
                clock.time = moment.plusSeconds(10)
                val skip = FakeSource {
                    assertEquals("directory-tail", it.cursor)
                    ArchiveReply.Page("public-plan", emptyList(), null, skippedListing = true)
                }
                val terminal = repo.synchronize(skip, RefreshMode.OBSERVATIONAL)
                assertEquals(1L, terminal.skippedListings)
                assertEquals(moment.plusSeconds(3), terminal.lastObservedAt)
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }

    @Test
    fun upgradesFixtureDatabaseVersionOneWithoutResettingCheckpointOrCounts() = runBlocking {
        val name = "prp4-migration-${UUID.randomUUID()}.db"
        try {
            val file = context.getDatabasePath(name)
            file.parentFile?.mkdirs()
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                // Minimal version-one table/row layout needed by the migrated status query.
                db.execSQL(
                    """
                    CREATE TABLE archive_sync (
                        source TEXT PRIMARY KEY, generation INTEGER NOT NULL,
                        mode TEXT, revision TEXT, cursor TEXT, pages INTEGER NOT NULL,
                        complete_revision TEXT, complete_at INTEGER, failure TEXT, retry_at INTEGER
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE TABLE archive_entry (source TEXT NOT NULL, kind TEXT NOT NULL, source_id TEXT, " +
                        "title TEXT, broadcast_wall_time TEXT, parent_kind TEXT, parent_id TEXT)",
                )
                db.execSQL("INSERT INTO archive_entry (source, kind) VALUES (?, 'PROGRAMME')", arrayOf(namespace.value))
                db.execSQL(
                    "INSERT INTO archive_sync (source, generation, mode, revision, cursor, pages) " +
                        "VALUES (?, 1, 'FULL', 'r1', 'legacy-tail', 2)",
                    arrayOf(namespace.value),
                )
                db.version = 1
            }
            ArchiveRepository(context, name).use { repo ->
                val state = repo.status(namespace)
                assertEquals("legacy-tail", state.checkpoint)
                assertEquals(ArchiveCounts(0, 1, 0), state.counts)
                assertEquals(2L, state.committedPages)
                assertEquals(0L, state.skippedListings)
                assertNull(state.lastObservedAt)
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }

    @Test
    fun legacyCatalogueKeepsRowsAndSearchAndUsesOrderedShelfIndices() = runBlocking {
        val conditions = listOf(
            Triple(EntryKind.PROGRAMME, null, "archive_browse_programmes"),
            Triple(EntryKind.EPISODE, null, "archive_browse_episodes"),
            Triple(EntryKind.PROGRAMME, third.key, "archive_browse_parent_programmes"),
            Triple(EntryKind.EPISODE, wiernik.key, "archive_browse_parent_episodes"),
        )
        for (version in listOf(2, 3)) {
            val name = "prp10-migration-$version-${UUID.randomUUID()}.db"
            try {
                ArchiveRepository(context, name).use { repo -> repo.seed() }
                SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                    conditions.forEach { (_, _, index) -> database.execSQL("DROP INDEX $index") }
                    if (version == 2) database.execSQL("DROP TABLE archive_programme_import") else database.execSQL(
                        "INSERT INTO archive_programme_import VALUES (?, ?, ?)",
                        arrayOf(namespace.value, wiernik.id.sourceKey, "/trojka/audycje/wiernik,9101"),
                    )
                    database.version = version
                }
                ArchiveRepository(context, name).use { reopened ->
                    assertEquals(inventoryCounts, reopened.status(namespace).counts)
                    assertEquals("/trojka/audycje/wiernik,9101".takeIf { version == 3 }, reopened.programmeImportPath(wiernik.id))
                    assertTrue(reopened.search("rocka klasyka wg wiernika").any { it.key == wiernik.key })
                    assertEquals(listOf(wiernik), reopened.entries(namespace, EntryKind.PROGRAMME, third.key, 1))
                    assertTrue(reopened.entries(namespace, EntryKind.EPISODE, wiernik.key, 1).isNotEmpty())
                }
                ArchiveDatabase(context, name).use { upgraded ->
                    val database = upgraded.readableDatabase
                    assertEquals(8, database.version)
                    for ((kind, parent, index) in conditions) {
                        val (sql, args) = browseStatement(namespace, kind, parent, 8, 0)
                        val plan = database.rawQuery("EXPLAIN QUERY PLAN $sql", args).use { cursor ->
                            buildList { while (cursor.moveToNext()) add(cursor.getString(3)) }
                        }.joinToString()
                        assertTrue("Expected matching ordered index $index; actual: $plan", index in plan)
                        assertFalse("Sorting would nullify the shelf LIMIT: $plan", "TEMP B-TREE" in plan)
                    }
                }
            } finally { context.deleteDatabase(name) }
        }
        Unit
    }

    @Test
    fun scopedObservationOfChangedRowsInvalidatesUnscopedCompleteSnapshot() = runBlocking {
        ArchiveRepository(context, null).use { repo ->
            repo.seed()
            val renamed = itemPart1.copy(title = "Nowe archiwalne nagranie")
            val source = object : ScopedObservation {
                override val namespace = this@ArchiveRepositoryTest.namespace
                override val checkpointScope = "programme:observed"
                override suspend fun fetch(request: ArchiveRequest): ArchiveReply =
                    ArchiveReply.Page("observational", listOf(renamed), null)
            }
            val scoped = repo.synchronize(source, RefreshMode.OBSERVATIONAL)
            assertEquals(IndexCoverage.PARTIAL, scoped.coverage)
            val global = repo.status(namespace)
            assertEquals(IndexCoverage.PARTIAL, global.coverage)
            assertNull(global.lastCompleteRevision)
            assertNull(global.lastCompleteAt)
            assertEquals(inventoryCounts, global.counts)
            assertEquals(listOf(renamed), repo.search("nowe archiwalne nagranie"))
        }
        Unit
    }

    private suspend fun ArchiveRepository.seed() {
        val state = synchronize(FakeSource { ArchiveReply.Page("base", inventory, null, inventoryCounts) })
        assertEquals(IndexCoverage.COMPLETE, state.coverage)
        assertFalse(state.counts.isEmpty)
    }

    private inner class FakeSource(private val reply: suspend (ArchiveRequest) -> ArchiveReply) : ArchiveSource {
        override val namespace = this@ArchiveRepositoryTest.namespace
        val requests = mutableListOf<ArchiveRequest>()
        override suspend fun fetch(request: ArchiveRequest): ArchiveReply {
            requests += request
            return reply(request)
        }
    }

    private class TestClock(var time: Instant) : Clock() {
        var advanceAfterNextRead: Instant? = null

        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(time, zone)
        override fun instant(): Instant = time.also {
            advanceAfterNextRead?.let { next ->
                time = next
                advanceAfterNextRead = null
            }
        }
    }
}
