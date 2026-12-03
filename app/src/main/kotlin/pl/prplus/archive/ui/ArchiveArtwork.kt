package pl.prplus.archive.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import pl.prplus.archive.playback.appArtworkCache
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import android.graphics.Bitmap
import pl.prplus.archive.catalog.PublicArtwork
import pl.prplus.archive.catalog.PublicStationLogos
import pl.prplus.archive.catalog.PublicStationBranding
import pl.prplus.archive.catalog.Station
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import pl.prplus.archive.catalog.ArchiveId

/** Station artwork has its own identity and never inherits a programme image. */
@Composable
internal fun ArchiveEntryArtwork(row: ArchiveRow, modifier: Modifier = Modifier) {
    val station = row.entry as? Station
    ArchiveArtwork(row.programme ?: row.entry.title, modifier, row.artworkProgramme, row.artworkRef, station?.id,
        fallbackArtworkRef = row.fallbackArtworkRef)
}

/** A published image, with the original on-device cover as fallback. */
@Composable
internal fun ArchiveArtwork(
    title: String, modifier: Modifier = Modifier, programme: ArchiveId? = null,
    artworkRef: String? = null, station: ArchiveId? = null, fallbackArtworkRef: String? = null,
) {
    val reference = if (station != null) PublicStationLogos.reference(station)
        else artworkRef?.takeIf { programme != null && PublicArtwork.url(it) != null }
    val fallback = fallbackArtworkRef?.takeIf { station == null && programme != null && PublicArtwork.url(it) != null }
    val state = rememberArchiveArtworkState(reference, fallback)
    if (state.pending && state.bitmap == null) Box(modifier.aspectRatio(1f))
    else ArchiveArtworkFrame(title, modifier, programme, station, state.bitmap)
}

internal data class ArtworkState(val bitmap: Bitmap?, val pending: Boolean = false, val sourceRef: String? = null)

/** Prefer the primary when local pixels exist. On a cold primary miss, a
 * programme fallback may appear from local storage while the origin responds.
 * Never fetch the fallback from the network until the primary fails. */
internal suspend fun resolveArchiveArtwork(
    cache: ProgrammeArtworkCache, primary: String, secondary: String?, publish: (ArtworkState) -> Unit,
): Unit = coroutineScope {
    val fallbackRef = secondary?.takeUnless { it == primary }
    var standIn: Job? = null
    val main = cache.load(primary) { retained ->
        if (retained != null) publish(ArtworkState(retained, sourceRef = primary))
        else if (fallbackRef != null) standIn = launch {
            cache.readRetained(fallbackRef)?.let { publish(ArtworkState(it, sourceRef = fallbackRef)) }
        }
    }
    // The local probe cannot replace a resolved primary after it has completed.
    standIn?.cancelAndJoin()
    if (main != null) {
        publish(ArtworkState(main, sourceRef = primary))
        return@coroutineScope
    }
    if (fallbackRef == null) {
        publish(ArtworkState(null))
        return@coroutineScope
    }
    // A hard rejection immediately drops the old primary, even if resolving the
    // fallback itself now takes time. Its existing local pixels may stay visible.
    val known = cache.peek(fallbackRef)
    publish(ArtworkState(known, pending = known == null, sourceRef = fallbackRef.takeIf { known != null }))
    val fallback = cache.load(fallbackRef) { retained ->
        if (retained != null) publish(ArtworkState(retained, sourceRef = fallbackRef))
    }
    publish(ArtworkState(fallback, sourceRef = fallbackRef.takeIf { fallback != null }))
}

/** The same admitted source and application cache as ArchiveArtwork, also for hero palettes. */
@Composable
internal fun rememberArchiveArtworkBitmap(artworkRef: String?, fallbackArtworkRef: String? = null): Bitmap? =
    rememberArchiveArtworkState(artworkRef, fallbackArtworkRef).bitmap

@Composable
internal fun rememberArchiveArtworkState(reference: String?, fallback: String? = null): ArtworkState {
    val context = LocalContext.current
    val cache = remember(context) { appArtworkCache(context) }
    val owner = remember(context) { context.artworkLifecycleOwner() }
    val scope = rememberCoroutineScope()
    val primary = (reference ?: fallback)?.takeIf { cache?.admits(it) == true }
        ?: fallback?.takeIf { cache?.admits(it) == true }
    val secondary = fallback?.takeIf { it != primary && cache?.admits(it) == true }
    fun initial(): ArtworkState {
        val main = primary?.let { cache?.peek(it) }
        val cached = main ?: secondary?.let { cache?.peek(it) }
        return ArtworkState(cached, primary != null && cached == null,
            if (main != null) primary else secondary?.takeIf { cached != null })
    }
    var state by remember(cache, primary, secondary) { mutableStateOf(initial()) }
    DisposableEffect(cache, primary, secondary, owner) {
        var request: Job? = null
        fun start() {
            if (primary != null && cache != null && request?.isActive != true) {
                state = initial()
                request = scope.launch { resolveArchiveArtwork(cache, primary, secondary) { state = it } }
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> start()
                Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> request?.cancel()
                else -> Unit
            }
        }
        owner?.lifecycle?.addObserver(observer)
        // addObserver replays ON_START synchronously for an already started lifecycle.
        if (owner == null) start()
        onDispose {
            owner?.lifecycle?.removeObserver(observer)
            request?.cancel()
        }
    }
    return state
}

@Composable
internal fun ArchiveArtworkFrame(title: String, modifier: Modifier = Modifier, programme: ArchiveId? = null,
    station: ArchiveId? = null, bitmap: Bitmap?) {
    val design = remember(programme, title) { programmeCoverDesign(programme, title) }
    val identity = programme?.let { Modifier.testTag(programmeCoverTag(it)) } ?: Modifier
    Box(modifier.aspectRatio(1f)) {
        val image = bitmap
        if (image != null) {
            val tag = if (station != null) "published-station-art:${station.sourceKey}" else "published-programme-art"
            Box(Modifier.matchParentSize().testTag(tag)) {
                if (station != null) PublishedStationLogoFrame(image, station, Modifier.matchParentSize())
                else PublishedArtworkFrame(image, Modifier.matchParentSize().then(identity))
            }
        } else Canvas(Modifier.matchParentSize().clip(RoundedCornerShape(14.dp)).then(identity)) {
            scale(size.width / 100f, size.height / 100f, pivot = Offset.Zero) {
                when (design.motif) {
                    CoverMotif.VINYL_PICK -> vinylPick()
                    CoverMotif.DUB_ECHO -> dubEcho()
                    else -> genericCover(design)
                }
            }
        }
    }
}

// Resolved station brands include the actual background. A raw menu mark
// falls back to the observed station color (neutral for the other three).
@Composable
internal fun PublishedStationLogoFrame(image: Bitmap, station: ArchiveId, modifier: Modifier = Modifier) {
    val plate = PublicStationBranding.defaultBackground(station.sourceKey)?.let { Color(it) }
        ?: if (station.sourceKey == "pr24") Color(0xff202124) else Color.White
    PublishedArtworkFrame(image, modifier.background(plate))
}

// No fill or clip: Fit preserves every source pixel and the surrounding
// surface remains visible through the unoccupied space and image alpha.
@Composable
internal fun PublishedArtworkFrame(image: Bitmap, modifier: Modifier = Modifier) {
    Image(image.asImageBitmap(), contentDescription = null, modifier = modifier,
        alignment = androidx.compose.ui.Alignment.Center, contentScale = ContentScale.Fit)
}

private fun Context.artworkLifecycleOwner(): LifecycleOwner? {
    var current: Context = this
    while (true) {
        if (current is LifecycleOwner) return current
        val next = (current as? ContextWrapper)?.baseContext ?: return null
        if (next === current) return null
        current = next
    }
}

internal fun programmeCoverTag(programme: ArchiveId) = "programme-cover:${programme.namespace.value}:${programme.sourceKey}"

private val square = Size(100f, 100f)
private val pickGold = Color(0xFFFFCD78)
private val redLine = Color(0xFFF07863)
private val record = Color(0xFF272033)
private val dubMint = Color(0xFF66DEBD)
private val dubYellow = Color(0xFFE4DB76)
private val dubBlack = Color(0xFF142E2E)

private val pickSilhouette = Path().apply {
    moveTo(49f, 28f)
    cubicTo(61f, 23f, 84f, 26f, 88f, 39f)
    cubicTo(92f, 52f, 76f, 76f, 64f, 82f)
    cubicTo(55f, 86f, 46f, 74f, 41f, 64f)
    cubicTo(34f, 52f, 34f, 34f, 49f, 28f)
    close()
}

private val pickPulse = Path().apply {
    moveTo(46f, 54f)
    lineTo(54f, 54f)
    lineTo(59f, 42f)
    lineTo(66f, 65f)
    lineTo(71f, 53f)
    lineTo(80f, 53f)
}

private val vinylAccent = Path().apply {
    moveTo(0f, 72f)
    lineTo(100f, 21f)
    lineTo(100f, 36f)
    lineTo(0f, 88f)
    close()
}

private fun DrawScope.vinylPick() {
    drawRect(Brush.linearGradient(listOf(Color(0xFF552844), Color(0xFF1B1829)), Offset.Zero, Offset(100f, 100f)), size = square)
    drawPath(vinylAccent, redLine)
    val centre = Offset(38f, 49f)
    drawCircle(record, 34f, centre)
    drawCircle(Color(0xFFB3656E), 32.5f, centre, style = Stroke(1.4f))
    for (radius in listOf(26f, 21f, 16f)) {
        drawArc(Color(0xFF8A5867), -68f, 298f, useCenter = false,
            topLeft = centre - Offset(radius, radius), size = Size(radius * 2f, radius * 2f), style = Stroke(1.35f))
    }
    drawCircle(redLine, 9f, centre)
    drawCircle(record, 3.4f, centre)
    drawPath(pickSilhouette, Color(0xFF161624), alpha = .70f, style = Stroke(4.8f))
    drawPath(pickSilhouette, pickGold)
    drawPath(pickPulse, record, style = Stroke(3.5f, cap = StrokeCap.Round))
    drawLine(redLine, Offset(11f, 90f), Offset(29f, 90f), 2f, StrokeCap.Round)
}

private fun DrawScope.dubEcho() {
    drawRect(Brush.linearGradient(listOf(Color(0xFF316259), dubBlack), Offset.Zero, Offset(100f, 100f)), size = square)
    drawLine(Color(0xFF3C8074), Offset(-4f, 83f), Offset(101f, 19f), 16f)
    val centre = Offset(42f, 51f)
    drawCircle(dubBlack, 35f, centre)
    drawCircle(dubMint, 31f, centre, style = Stroke(7f))
    drawCircle(Color(0xFF478F83), 20f, centre, style = Stroke(2f))
    drawArc(dubYellow, -35f, 234f, useCenter = false, topLeft = Offset(25f, 34f),
        size = Size(34f, 34f), style = Stroke(3.9f, cap = StrokeCap.Round))
    drawCircle(dubYellow, 8.6f, centre)
    drawCircle(dubBlack, 2.8f, centre)
    for ((x, radius) in listOf(72f to 4.9f, 82f to 3.7f, 91f to 2.6f)) {
        drawCircle(dubYellow, radius, Offset(x, 27f))
    }
    for (index in 0..2) {
        drawLine(dubMint, Offset(62f + index * 3, 81f + index * 4), Offset(90f, 81f + index * 4),
            1.65f, StrokeCap.Round)
    }
}

private data class Palette(val night: Color, val middle: Color, val accent: Color, val light: Color)

private val palettes = listOf(
    Palette(Color(0xFF192633), Color(0xFF335368), Color(0xFF82D3D8), Color(0xFFDFEFEC)),
    Palette(Color(0xFF302038), Color(0xFF634065), Color(0xFFDBA0CD), Color(0xFFF8DDCA)),
    Palette(Color(0xFF243333), Color(0xFF506145), Color(0xFFB4CF8D), Color(0xFFECE8BD)),
    Palette(Color(0xFF38272B), Color(0xFF7D4C46), Color(0xFFF2A379), Color(0xFFFFDEB1)),
    Palette(Color(0xFF202742), Color(0xFF494984), Color(0xFFA8AFE9), Color(0xFFE5DDF3)),
    Palette(Color(0xFF322B22), Color(0xFF6B5A37), Color(0xFFE2BF72), Color(0xFFFFEAD0)),
)

private fun DrawScope.genericCover(design: ProgrammeCoverDesign) {
    val (night, middle, accent, light) = palettes[design.palette]
    drawRect(Brush.linearGradient(listOf(middle, night), Offset.Zero, Offset(100f, 100f)), size = square)
    scale(if (design.mirrored) -1f else 1f, 1f, Offset(50f, 50f)) {
        when (design.motif) {
            CoverMotif.SIGNAL -> {
                for (i in 0..4) {
                    val x = 24f + i * 13f
                    val y = listOf(10f, 19f, 28f, 21f, 12f)[i]
                    drawLine(accent, Offset(x, 49f - y), Offset(x, 49f + y), 7f, StrokeCap.Round)
                }
                drawCircle(light, 3f, Offset(77f, 26f))
            }
            CoverMotif.ORBIT -> {
                drawCircle(night, 33f, Offset(48f, 50f))
                drawCircle(accent, 26f, Offset(48f, 50f), style = Stroke(4.7f))
                drawLine(light, Offset(23f, 67f), Offset(76f, 34f), 4f, StrokeCap.Round)
                drawCircle(light, 8f, Offset(66f, 40f))
            }
            CoverMotif.CROSSING -> {
                drawLine(accent, Offset(22f, 69f), Offset(67f, 24f), 15f, StrokeCap.Round)
                drawLine(middle, Offset(36f, 76f), Offset(81f, 31f), 16f, StrokeCap.Round)
                drawLine(light, Offset(36f, 76f), Offset(81f, 31f), 8f, StrokeCap.Round)
                drawCircle(accent, 4f, Offset(69f, 72f))
            }
            else -> Unit // the two special covers never select a generic palette
        }
        drawLine(accent, Offset(12f, 90f), Offset(24f, 90f), 1.8f, StrokeCap.Round)
        drawCircle(light, 1.6f, Offset(86f, 12f))
    }
}
