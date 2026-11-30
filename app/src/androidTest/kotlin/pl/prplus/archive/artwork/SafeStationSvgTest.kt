package pl.prplus.archive.artwork

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.ui.SafeStationSvg
import pl.prplus.archive.ui.composeStationBrand

@RunWith(AndroidJUnit4::class)
class SafeStationSvgTest {
    @Test fun inlineWhitePathKeepsAspectAndTransparencyOnBrandColor() {
        val mark = requireNotNull(SafeStationSvg.render(
            """<svg xmlns="http://www.w3.org/2000/svg" class="block w-[93px]" viewBox="0 0 126 43" fill="none" aria-label="logo">
                <path fill="#fff" fill-rule="evenodd" clip-rule="evenodd" d="M10 5H116V38H10Z"/></svg>"""))
        assertEquals(512, mark.width)
        assertEquals(175, mark.height)
        assertEquals(Color.TRANSPARENT, mark.getPixel(0, 0))
        assertEquals(Color.WHITE, mark.getPixel(mark.width / 2, mark.height / 2))
        val background = 0xfff68e1e.toInt()
        val composed = composeStationBrand(mark, background)
        assertEquals(512, composed.width)
        assertEquals(512, composed.height)
        assertEquals(background, composed.getPixel(256, 20))
        assertEquals(background, composed.getPixel(20, 256))
        assertEquals(Color.WHITE, composed.getPixel(256, 256))
    }

    @Test fun externalStyleAndGroupTransformRenderDarkGlyphOnYellowPlate() {
        val mark = requireNotNull(SafeStationSvg.render(
            """<?xml version="1.0" encoding="UTF-8"?>
                <svg xmlns="http://www.w3.org/2000/svg" version="1.1" viewBox="0 0 100 40">
                <style type="text/css">.st0{fill:#000000;}</style>
                <g transform="translate(10 5)"><rect class="st0" width="80" height="30"/></g></svg>"""))
        assertEquals(Color.BLACK, mark.getPixel(mark.width / 2, mark.height / 2))
        assertEquals(Color.TRANSPARENT, mark.getPixel(0, 0))
        val background = 0xfffff402.toInt()
        val composed = composeStationBrand(mark, background)
        assertEquals(background, composed.getPixel(256, 20))
        assertEquals(Color.BLACK, composed.getPixel(256, 256))
    }

    @Test fun refusesActiveOrUnboundedVectorMarkup() {
        for (body in listOf(
            """<script>alert(1)</script><path d="M0 0H20V20Z"/>""",
            """<foreignObject><div>text</div></foreignObject>""",
            """<image href="https://evil.invalid/logo.png" width="20" height="20"/>""",
            """<use href="#external"/>""",
            """<path onload="alert(1)" d="M0 0H20V20Z"/>""",
            """<path fill="url(https://evil.invalid/paint)" d="M0 0H20V20Z"/>""",
            """<path d="M0 0L1e30 1e30Z"/>""",
            """<style>.st0{fill:url(https://evil.invalid/paint)}</style><path class="st0" d="M0 0H20V20Z"/>""",
        )) assertNull(body, SafeStationSvg.render("""<svg viewBox="0 0 20 20">$body</svg>"""))
        assertNull(SafeStationSvg.render("""<!DOCTYPE svg [<!ENTITY x SYSTEM "file:///etc/passwd">]><svg viewBox="0 0 20 20">&x;</svg>"""))
        assertNull(SafeStationSvg.render("""<svg viewBox="0 0 10000000 20"><path d="M0 0H20V20Z"/></svg>"""))
    }
}
