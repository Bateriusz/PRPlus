package pl.prplus.archive.catalog

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PublicStationBrandingTest {
    private val jedynka = "https://jedynka.polskieradio.pl/"
    private val trojka = "https://trojka.polskieradio.pl/"
    private val dwojka = "https://www.polskieradio.pl/8,Dwojka"
    private val czworka = "https://www.polskieradio.pl/10,Czworka"
    private val dwImage = "https://static.prsa.pl/b1d62fd1-7370-4c78-8a71-2e2cd153e547.file"
    private val czImage = "https://static.prsa.pl/App_Themes/_Czworka_v2/assets/images/logotyp_poziomy.eps.svg"
    private val svg = """<svg xmlns="http://www.w3.org/2000/svg" aria-label="logo" viewBox="0 0 126 43"><path fill="#fff" d="M0 0H126V43H0Z"/></svg>"""

    @Test fun inlineHeaderSvgUsesRootCssVariableAndIgnoresSharedNavigation() = runBlocking {
        val calls = mutableListOf<String>()
        val brand = PublicStationBranding.resolve("jedynka") { url, css ->
            calls += url
            assertFalse(css)
            """<style>@layer theme{:host,:root{--color-orange:#f68e1e}}@layer utilities{.bg-orange{background-color:var(--color-orange)}}html[data-national-mourning]{--color-orange:#888}</style>
                <header><nav><ul><li class="bg-orange"><a href="/">$svg</a></li></ul></nav></header>
                <footer><svg aria-label="logo"><path fill="#000"/></svg></footer>"""
        }
        assertEquals(listOf(jedynka), calls)
        assertEquals(0xfff68e1e.toInt(), brand!!.backgroundArgb)
        assertTrue((brand.logo as StationLogoSource.InlineSvg).xml.contains("126 43"))
    }

    @Test fun trojkaUsesOnlyItsLinkedStylesheetAndChangesWithPublishedColor() = runBlocking {
        val cssUrl = trojka + "_next/static/css/station.css"
        val calls = mutableListOf<String>()
        val brand = PublicStationBranding.resolve("trojka") { url, css ->
            calls += url
            if (css) {
                assertEquals(cssUrl, url)
                ":root{--color-trojka:#c91063}.bg-trojka{background-color:var(--color-trojka)}"
            } else """<link rel="stylesheet" href="https://evil.invalid/styles.css"><link rel="stylesheet" href="/_next/static/css/station.css">
                <header><nav><li class="bg-trojka"><a href="/">${svg.replace("126 43", "113 40")}</a></li></nav></header>"""
        }
        assertEquals(listOf(trojka, cssUrl), calls)
        assertEquals(0xffc91063.toInt(), brand!!.backgroundArgb)
        assertTrue(brand.logo is StationLogoSource.InlineSvg)
    }

    @Test fun legacyDwojkaUsesScopedInlineBackgroundInsteadOfPortalLogo() = runBlocking {
        val brand = PublicStationBranding.resolve("dwojka") { url, css ->
            assertEquals(dwojka, url); assertFalse(css)
            """<style>.dwojka #onAirModern .audition-program .logo{background:url("//static.prsa.pl/b1d62fd1-7370-4c78-8a71-2e2cd153e547.file") left center no-repeat}
                .dwojka #onAirModern .audition-program{background-color:#009e61}.logo{background:url("https://evil.invalid/x.png")}</style>
                <body class="dwojka"><div id="onAirModern" data-antenna-id="2"><div class="audition-program"><div class="logo-wrapper"><div class="logo"></div></div></div></div></body>"""
        }
        assertEquals(StationLogoSource.ImageUrl(dwImage), brand!!.logo)
        assertEquals(0xff009e61.toInt(), brand.backgroundArgb)
    }

    @Test fun czworkaResolvesCssRelativeToStylesheetNotDocument() = runBlocking {
        val cssUrl = "https://static.prsa.pl/App_Themes/_Czworka_v2/dist/Main.css?v=1.0.8944.15773"
        val calls = mutableListOf<String>()
        val brand = PublicStationBranding.resolve("czworka") { url, css ->
            calls += url
            if (css) """.sticky-menu-content__logo{background-image:url("../assets/images/logotyp_poziomy.eps.svg")}
                .sticky-menu-wrapper{background-color:rgb(255,244,2)}"""
            else """<link rel="stylesheet" href="//static.prsa.pl/App_Themes/_Czworka_v2/dist/Main.css?v=1.0.8944.15773">
                <body class="czworka"><div class="sticky-menu-wrapper"><a class="sticky-menu-content__logo" title="Czwórka" href="/10"></a></div></body>"""
        }
        assertEquals(listOf(czworka, cssUrl), calls)
        assertEquals(StationLogoSource.ImageUrl(czImage), brand!!.logo)
        assertEquals(0xfffff402.toInt(), brand.backgroundArgb)
    }

    @Test fun refusesUnscopedHeaderAndExternalResources() = runBlocking {
        assertNull(PublicStationBranding.resolve("jedynka") { _, _ ->
            """<header><a href="/">$svg</a></header>"""
        })
        val calls = mutableListOf<String>()
        val brand = PublicStationBranding.resolve("jedynka") { url, _ ->
            calls += url
            """<link rel="stylesheet" href="https://evil.invalid/a.css">
                <header><nav><li class="bg-orange"><a href="/"><img src="https://static.prsa.pl.evil/logo.png"></a></li></nav></header>"""
        }
        assertNull(brand)
        assertEquals(listOf(jedynka), calls)
    }

    @Test fun knownLegacyAssetsSurviveUnavailableHomepageAndOtherStationsStayScoped() = runBlocking {
        val missing = PublicStationBranding.resolve("dwojka") { url, css ->
            assertEquals(dwojka, url); assertFalse(css); null
        }
        assertEquals(StationLogoSource.ImageUrl(dwImage), missing!!.logo)
        assertEquals(0xff009e61.toInt(), missing.backgroundArgb)
        assertNull(PublicStationBranding.resolve("jedynka") { _, _ -> null })
    }

    @Test fun scopedImageCanReplaceInlineSvgWithoutAdmittingUnknownHosts() = runBlocking {
        val img = jedynka + "_next/static/media/station.123.png"
        val actual = PublicStationBranding.resolve("jedynka") { _, _ ->
            """<header><nav><li class="bg-orange" style="background-color:#f68e1e"><a href="/"><img src="/_next/static/media/station.123.png"></a></li></nav></header>"""
        }
        assertEquals(StationLogoSource.ImageUrl(img), actual!!.logo)
        assertEquals(0xfff68e1e.toInt(), actual.backgroundArgb)
    }

    @Test fun previouslyObservedLegacyAssetAndColorSurviveMissingCss() = runBlocking {
        val brand = PublicStationBranding.resolve("czworka") { _, css ->
            if (css) null else """<body class="czworka"><div class="sticky-menu-wrapper"><a class="sticky-menu-content__logo" title="Czwórka"></a></div></body>"""
        }
        assertEquals(StationLogoSource.ImageUrl(czImage), brand!!.logo)
        assertEquals(0xfffff402.toInt(), brand.backgroundArgb)
        assertNull(PublicStationBranding.resolve("pr24") { _, _ -> error("no network") })
    }
}
