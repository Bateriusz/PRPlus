package pl.prplus.archive.catalog

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.URI

class ProgrammeArtworkHtmlTest {
    private val path = "/trojka/audycje/nocne-studio,987"
    private val origin = "https://www.polskieradio.pl"
    private val id = ArchiveId(PublicRadioArchive.NAMESPACE, "trojka:987")
    private val title = "Wieczór & światło"
    private val uuid = "51454000-0000-4000-8000-000000000001"
    private val other = "51454000-0000-4000-8000-000000000002"
    private val hero = "https://static.prsa.pl/images/$uuid.file?format=700"

    @Test fun visibleProgrammeHeroWinsOverBackgroundSocialAndEpisodeDecoration() {
        val html = page("""<div class='relative bg-cover pb-10 pt-7'>
          <img alt='Wieczór &amp; światło' class='blur-sm' src='$hero'>
          <img alt="Wieczór &amp; światło" class="rounded-xl" style="background-image: url('data:image/svg+xml,synthetic')" loading="lazy"
            srcset="$hero 640w, $hero 1200w" src="$hero" data-credit="Autor &amp; autorka"></div>
          <img alt="Wieczór &amp; światło" src="https://static.prsa.pl/images/$other.file?format=700">
        """, social = hero)
        val found = ProgrammeArtworkHtml.inspect(html, id, path, title)
        assertEquals(uuid, found?.publisherImageId)
        assertEquals("Autor & autorka", found?.credit)
        assertEquals(URI.create(hero), found?.publisherUri)
    }

    @Test fun pictureAndLazySrcSetWorkButIdentityAndConflictingSourcesFailClosed() {
        val contents = """<header data-programme-hero="true"><picture>
          <source srcset="$hero 640w, $hero 1280w">
          <img alt="Wieczór &amp; światło" data-srcset="$hero 700w">
          </picture></header>"""
        assertEquals(ArtworkFinding.LOCATED, ProgrammeArtworkHtml.inspect(page(contents), id, path, title)?.finding)
        assertEquals(ArtworkFinding.REJECTED, ProgrammeArtworkHtml.inspect(
            page(contents, social = "https://static.prsa.pl/images/$other.file?format=700"), id, path, title,
        )?.finding)
        assertEquals(ArtworkFinding.REJECTED, ProgrammeArtworkHtml.inspect(page(contents, canonical = "$origin$path?page=2"), id, path, title)?.finding)
        assertNull(ProgrammeArtworkHtml.inspect(page(contents), id.copy(sourceKey = "dwojka:987"), path, title))
    }

    @Test fun knownEmptyHeaderDiffersFromUnrecognizedOrArtworkOnlyFromSocial() {
        assertEquals(ArtworkFinding.MISSING, ProgrammeArtworkHtml.inspect(
            page("<header data-programme-hero='true'></header>"), id, path, title,
        )?.finding)
        assertEquals(ArtworkFinding.REJECTED, ProgrammeArtworkHtml.inspect(
            page("<header data-programme-hero='true'></header>", social = hero), id, path, title,
        )?.finding)
        assertEquals(ArtworkFinding.REJECTED, ProgrammeArtworkHtml.inspect(
            page("<header data-programme-hero='true'><img alt='Logo' class='rounded-xl' src='$hero'></header>"), id, path, title,
        )?.finding)
        assertEquals(ArtworkFinding.REJECTED, ProgrammeArtworkHtml.inspect(page("<script>const fake = \"$hero\"</script>"), id, path, title)?.finding)
    }

    @Test fun hiddenInactiveAndUnfamiliarImagesAreNotVisibleProofOrConfirmedAbsence() {
        val image = """<img alt="Wieczór &amp; światło" src="$hero">"""
        val alternatives = listOf(
            "<div hidden>$image</div>", "<div aria-hidden='true'>$image</div>", "<article class='hidden'>$image</article>",
            "<div style='color:red;display: none !important'>$image</div>", "<noscript>$image</noscript>",
            "<template><template></template>$image</template>", """<img alt="Nieznana ilustracja" src="$hero">""",
        )
        for (element in alternatives) assertEquals(element, ArtworkFinding.REJECTED, ProgrammeArtworkHtml.inspect(
            page("<header data-programme-hero='true'>$element</header>"), id, path, title,
        )?.finding)
        assertEquals(ArtworkFinding.LOCATED, ProgrammeArtworkHtml.inspect(
            page("<header data-programme-hero='true'><div hidden>$image</div>$image</header>"), id, path, title,
        )?.finding)
    }

    @Test fun onlyAnActiveRecognisedEmptyHeroCanConfirmAbsence() {
        val empty = "<header data-programme-hero='true'></header>"
        val inactive = listOf(
            "<header data-programme-hero='true' hidden></header>",
            "<section hidden>$empty</section>",
            "<template>$empty</template>",
            "<noscript>$empty</noscript>",
            "$empty<template>$empty</template>",
        )
        for (markup in inactive) assertEquals(markup, ArtworkFinding.REJECTED, ProgrammeArtworkHtml.inspect(
            page(markup), id, path, title,
        )?.finding)
        assertEquals(ArtworkFinding.MISSING, ProgrammeArtworkHtml.inspect(page(empty), id, path, title)?.finding)
    }

    @Test fun structuralNavigationAndConflictingActualSrcCannotPromoteLazyMetadata() {
        val visible = """<img alt="Wieczór &amp; światło" src="$hero">"""
        val unapproved = "https://example.invalid/cover.webp"
        val alternatives = listOf(
            "<nav>$visible</nav>", "<footer>$visible</footer>", "<aside>$visible</aside>",
            """<img alt="Wieczór &amp; światło" src="$unapproved" data-src="$hero">""",
            """<img alt="Wieczór &amp; światło" srcset="$unapproved 700w, $hero 1200w" data-src="$hero">""",
            """<picture><source srcset="$unapproved 1200w"><img alt="Wieczór &amp; światło" src="$hero"></picture>""",
            """<picture hidden><source srcset="$hero 700w"><img alt="Wieczór &amp; światło"></picture>""",
        )
        for (markup in alternatives) assertEquals(markup, ArtworkFinding.REJECTED, ProgrammeArtworkHtml.inspect(
            page("<header data-programme-hero='true'>$markup</header>"), id, path, title,
        )?.finding)
        assertEquals(ArtworkFinding.LOCATED, ProgrammeArtworkHtml.inspect(
            page("<header data-programme-hero='true'><nav>$visible</nav>$visible</header>"),
            id, path, title,
        )?.finding)
    }

    @Test fun htmlAsciiWhitespaceSeparatesEveryClassToken() {
        val visible = "<div class='relative\tbg-cover\npb-10\u000cpt-7\r'></div>"
        assertEquals(ArtworkFinding.MISSING, ProgrammeArtworkHtml.inspect(page(visible), id, path, title)?.finding)
        for (separator in listOf(" ", "\t", "\n", "\r", "\u000c")) {
            val hidden = "<section class='wrapper${separator}hidden'>$visible</section>"
            assertEquals("class delimiter U+${separator.single().code.toString(16)}", ArtworkFinding.REJECTED,
                ProgrammeArtworkHtml.inspect(page(hidden), id, path, title)?.finding)
        }
    }

    @Test fun incompleteRecognisedHeroAndPictureSourceWithoutActiveFallbackAreUncertain() {
        val empty = "<header data-programme-hero='true'></header>"
        val open = "<header data-programme-hero='true'>"
        assertEquals(ArtworkFinding.REJECTED, ProgrammeArtworkHtml.inspect(page(empty + open), id, path, title)?.finding)
        val conditional = """<picture><source media="(width &lt; 0px)" srcset="$hero 640w">
            <img alt="Wieczór &amp; światło"></picture>"""
        assertEquals(ArtworkFinding.REJECTED, ProgrammeArtworkHtml.inspect(
            page("$open$conditional</header>"), id, path, title,
        )?.finding)
        val fallback = conditional.replace("""alt="Wieczór &amp; światło">""", "alt=\"Wieczór &amp; światło\" srcset=\"$hero\t640w\">")
        assertEquals(ArtworkFinding.LOCATED, ProgrammeArtworkHtml.inspect(
            page("$open$fallback</header>"), id, path, title,
        )?.finding)
        assertEquals(ArtworkFinding.MISSING, ProgrammeArtworkHtml.inspect(page(empty + empty), id, path, title)?.finding)
    }

    @Test fun closedPictureWithoutImgIsNotProofOfAbsence() {
        val pictures = listOf(
            "<picture></picture>",
            """<picture><source srcset="$hero 700w"></picture>""",
            """<picture><source data-srcset="$hero 700w"></picture>""",
        )
        for (picture in pictures) assertEquals(picture, ArtworkFinding.REJECTED, ProgrammeArtworkHtml.inspect(
            page("<header data-programme-hero='true'>$picture</header>"), id, path, title,
        )?.finding)
        assertEquals(ArtworkFinding.LOCATED, ProgrammeArtworkHtml.inspect(
            page("""<header data-programme-hero="true"><picture><source srcset="$hero 700w">
              <img alt="Wieczór &amp; światło" src="$hero"></picture></header>"""), id, path, title,
        )?.finding)
    }

    @Test fun srcsetMustUseBrowserCompatiblePositiveAndNonconflictingDescriptors() {
        fun status(value: String) = ProgrammeArtworkHtml.inspect(
            page("""<header data-programme-hero="true">
                <img alt="Wieczór &amp; światło" srcset="$value"></header>"""), id, path, title,
        )?.finding
        for (set in listOf(
            "$hero 0w", "$hero 0x", "$hero -2x", "$hero 3h", "$hero nonsense", "$hero 600w 1x",
            "$hero 640w, $hero 1x", "$hero 640w, $hero 640w", "$hero, $hero 1x",
            "$hero 6e999x", "$hero 1.x", "$hero 12.5w", "$hero 700w,",
        )) assertEquals(set, ArtworkFinding.REJECTED, status(set))
        for (set in listOf(hero, "$hero .5x, $hero 2e0x", "$hero 640w, $hero 828w, $hero 1200w"))
            assertEquals(set, ArtworkFinding.LOCATED, status(set))
    }

    @Test fun onlyUnambiguousCandidateSeparatorsAreRecognised() {
        fun status(set: String, withSrc: Boolean = false): ArtworkFinding? {
            val src = if (withSrc) "src='$hero'" else ""
            return ProgrammeArtworkHtml.inspect(
                page("""<header data-programme-hero="true">
                    <img alt="Wieczór &amp; światło" srcset="$set" $src></header>"""), id, path, title,
            )?.finding
        }
        for (bad in listOf("$hero,$hero 2x", "$hero,$hero", "$hero,, $hero 2x", ", $hero")) {
            assertEquals(bad, ArtworkFinding.REJECTED, status(bad))
            assertEquals(bad, ArtworkFinding.REJECTED, status(bad, withSrc = true))
        }
        assertEquals(ArtworkFinding.LOCATED, status("$hero, $hero 2x"))
        assertEquals(ArtworkFinding.LOCATED, status("$hero 640w,$hero 828w"))
    }

    @Test fun technicalLocatorRejectsUnapprovedSchemesOriginsAndAmbiguousRoutes() {
        val page = URI.create(origin + path)
        assertEquals(uuid, publisherImageId(hero, page))
        for (url in listOf(
            hero.replace("https", "http"), hero.replace("static.prsa.pl", "static.prsa.pl:443"),
            hero.replace("static.prsa.pl", "static.prsa.pl.invalid"), hero.replace("static.prsa.pl", "user@static.prsa.pl"),
            hero.replace("/images/", "/images/%2e%2e/images/"), hero.replace("/images/", "/images/../images/"),
            hero.replace("format=700", "format=700&name=other"), hero.replace("format=700", "format=1200"),
            hero.replace("https:", ""), hero + "#tracking", "/images/$uuid.file?format=700", "artwork:$uuid",
        )) assertNull(url, publisherImageId(url, page))
    }

    @Test fun unlistedPaginatedImportReadsCanonicalProgrammeAndKeepsEpisodeIdentity() = runBlocking {
        val requested = mutableListOf<String>()
        val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { route, _ ->
            requested += route
            val parts = route.split('/').joinToString(",") { JsonPrimitive(it).toString() }
            val data = """0:{"urlParts":[$parts]}
                |1:{"antenna":"trojka","categoryId":987,"total":1,"showName":${JsonPrimitive(title)},
                |"showEpisodes":[{"articleId":19,"title":"Nagranie","sounds":[]}]}
                |""".trimMargin().replace(",\n", ",")
            page("<header data-programme-hero='true'><img alt='Wieczór &amp; światło' data-src='$hero'></header>")
                .replace("</body>", "<script>self.__next_f.push([1,${JsonPrimitive(data)}])</script></body>")
        }, listOf(PublicStationDirectory("trojka", "Trójka")))
        val link = checkNotNull(source.previewLink("$origin$path?page=32"))
        val result = source.linkSource(link).fetch(ArchiveRequest(null, null)) as ArchiveReply.Page
        assertEquals(listOf(path), requested)
        assertEquals(id, result.artwork?.programme)
        assertEquals(uuid, result.artwork?.publisherImageId)
        assertEquals("trojka:987:19", result.entries.filterIsInstance<Episode>().single().id.sourceKey)
    }

    private fun page(content: String, social: String? = null, canonical: String = origin + path) =
        """<html><head><link rel="canonical" href="$canonical">
        <meta name="twitter:image" content="https://www.polskieradio.pl/images2/og-image.png">
        ${social?.let { """<meta property="og:image" content="$it">""" }.orEmpty()}
        </head><body><main>$content</main></body></html>"""
}
