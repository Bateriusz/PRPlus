package pl.prplus.archive.ui

import android.graphics.Bitmap
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import pl.prplus.archive.R
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.PublicArtwork
import pl.prplus.archive.catalog.PublicStationLogos
import kotlin.math.abs

internal fun archiveHeroSize(width: Dp): Dp = (width * .78f).coerceAtMost(286.dp)

/** Programme and episode/player share a single cover-size and layout role. Tiles and rows are separate. */
@Composable
internal fun ArchiveDetailHero(
    title: String,
    artTitle: String,
    programme: ArchiveId?,
    artworkRef: String?,
    stationId: ArchiveId?,
    modifier: Modifier = Modifier,
    coverTag: String,
    subtitle: String? = null,
    description: String? = null,
    actions: @Composable (() -> Unit)? = null,
    fallbackArtworkRef: String? = null,
) {
    val art = rememberArchiveArtworkState(artworkRef, fallbackArtworkRef)
    val cover = art.bitmap
    val source = art.sourceRef
    val colors = MaterialTheme.colorScheme
    val tone = remember(cover) { cover?.let(::artworkTone) } ?: colors.primary
    val washed = tone.copy(alpha = .19f)
    BoxWithConstraints(
        modifier.fillMaxWidth().drawWithCache {
            // A bounded sparse sample of an already decoded bitmap yields a
            // soft colour wash. No second bitmap, scaled blur or remote load.
            val backdrop = Brush.radialGradient(
                colors = listOf(washed, washed.copy(alpha = .08f), Color.Transparent),
                center = Offset(size.width * .5f, size.height * .18f),
                radius = maxOf(size.width * .85f, size.height * .55f, 1f),
            )
            onDrawBehind { drawRect(backdrop) }
        }.testTag("archive-detail-hero"),
    ) {
        val coverSize = LocalArchiveHeroSize.current.coerceAtMost(maxWidth)
        Column(
            Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.size(coverSize).clip(RoundedCornerShape(24.dp))
                    .background(colors.surfaceContainerHigh).testTag(coverTag),
            ) {
                if (!art.pending || cover != null) {
                    ArchiveArtworkFrame(artTitle, Modifier.matchParentSize(), programme = programme, bitmap = cover)
                }
                ArchiveCornerStationMark(stationId, source, cover, Modifier.align(Alignment.TopEnd).padding(8.dp), iconSize = 48.dp)
            }
            Text(
                title, Modifier.fillMaxWidth().padding(horizontal = 12.dp).semantics { heading() },
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            )
            subtitle?.let {
                Text(it, Modifier.fillMaxWidth().padding(horizontal = 12.dp), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            actions?.invoke()
            ArchiveDetailDescription(description, Modifier.padding(horizontal = 12.dp))
        }
    }
}

@Composable
internal fun ArchiveDetailDescription(description: String?, modifier: Modifier = Modifier) {
    val body = description?.takeIf(String::isNotBlank) ?: return
    var expanded by rememberSaveable(body) { mutableStateOf(false) }
    var canExpand by remember(body) { mutableStateOf(false) }
    val stateLabel = stringResource(if (expanded) R.string.archive_description_expanded else R.string.archive_description_collapsed)
    Column(modifier.fillMaxWidth().testTag("archive-detail-description")) {
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else 3,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) canExpand = it.hasVisualOverflow },
        )
        if (canExpand || expanded) {
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.semantics { stateDescription = stateLabel }.testTag("archive-description-toggle"),
            ) { Text(stringResource(if (expanded) R.string.archive_description_less else R.string.archive_description_more)) }
        }
    }
}

@Composable
internal fun ArchiveHeroPlay(
    onClick: () -> Unit,
    playing: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @DrawableRes iconRes: Int? = null,
    @StringRes labelRes: Int? = null,
) {
    FilledIconButton(onClick = onClick, enabled = enabled, modifier = modifier.size(60.dp)) {
        ArchiveGlyph(
            iconRes ?: if (playing) R.drawable.prp_pause else R.drawable.prp_play,
            labelRes ?: if (playing) R.string.player_pause else R.string.archive_play,
            MaterialTheme.colorScheme.onPrimary,
        )
    }
}

@Composable
internal fun ProgrammeGridTile(row: ArchiveRow, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val title = row.entry.title
    val programme = row.artworkProgramme
    val art = rememberArchiveArtworkState(row.artworkRef)
    val cover = art.bitmap
    val logo = row.stationId?.let(PublicStationLogos::reference)
    val publishedUrl = PublicArtwork.url(row.artworkRef)
    val stationAsset = logo?.let(PublicStationLogos::url)?.substringBefore('?')
    val stationOnly = publishedUrl != null && publishedUrl.substringBefore('?') == stationAsset
    val renderCover = cover.takeUnless { stationOnly }
    val showTitle = stationOnly || row.sharedProgrammeArtwork || (!art.pending && renderCover == null)
    val tileShape = RoundedCornerShape(18.dp)
    Box(
        modifier.aspectRatio(1f).clip(tileShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(role = Role.Button, onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = title }
            .testTag("row:${row.key.id.sourceKey}"),
    ) {
        // Keep the exact image bounds while checking persisted disk data.
        Box(Modifier.matchParentSize().testTag("archive-row-art")) {
            if (!art.pending || renderCover != null || stationOnly) {
                ArchiveArtworkFrame(title, Modifier.matchParentSize(), programme = programme, bitmap = renderCover)
            }
        }
        ArchiveCornerStationMark(row.stationId, art.sourceRef.takeIf { renderCover != null }, renderCover,
            Modifier.align(Alignment.TopEnd).padding(6.dp), iconSize = 38.dp)
        if (showTitle) {
            // No visible duplicate on source covers associated to the exact
            // programme. Missing or station-only art still identifies its tile.
            Text(
                title,
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .96f))
                    .padding(horizontal = 8.dp, vertical = 6.dp).testTag("archive-cover-fallback-title"),
                style = MaterialTheme.typography.titleSmall,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ArchiveCornerStationMark(station: ArchiveId?, coverRef: String?, cover: Bitmap?, modifier: Modifier, iconSize: Dp) {
    val id = station ?: return
    val ref = PublicStationLogos.reference(id) ?: return
    val mark = rememberArchiveArtworkBitmap(ref)
    val embedded = remember(coverRef, cover, mark) {
        val original = PublicArtwork.url(coverRef)
        (original != null && original == PublicStationLogos.url(ref)) ||
            (cover != null && mark != null && containsStationMark(cover, mark))
    }
    if (embedded) return
    Box(
        modifier.size(iconSize).clip(RoundedCornerShape(9.dp))
            .testTag("archive-cover-station-mark:${id.sourceKey}"),
    ) {
        ArchiveArtworkFrame(id.sourceKey, Modifier.matchParentSize(), station = id, bitmap = mark)
        if (mark == null) {
            val short = when (id.sourceKey) {
                "jedynka" -> "1"
                "dwojka" -> "2"
                "trojka" -> "3"
                "czworka" -> "4"
                "pr24" -> "24"
                "dzieci" -> "D"
                "chopin" -> "Ch"
                else -> ""
            }
            Text(short, Modifier.align(Alignment.Center).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(3.dp))
                .padding(horizontal = 3.dp), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
        }
    }
}
private fun artworkTone(bitmap: Bitmap): Color? = runCatching {
    var r = 0; var g = 0; var b = 0; var n = 0
    for (y in 0..3) for (x in 0..3) {
        val pixel = bitmap.getPixel((2 * x + 1) * bitmap.width / 8, (2 * y + 1) * bitmap.height / 8)
        if (pixel ushr 24 < 128) continue
        r += pixel ushr 16 and 255
        g += pixel ushr 8 and 255
        b += pixel and 255
        n++
    }
    if (n == 0) null else Color(r / n, g / n, b / n)
}.getOrNull()

/**
 * Suppress unmistakable repeats of this same known station picture in cover
 * corners. No OCR/classifier guesses, no suppression for a flat/ambiguous mark.
 */
internal fun containsStationMark(cover: Bitmap, mark: Bitmap): Boolean = runCatching {
    if (cover.width < 48 || cover.height < 48 || mark.width < 12 || mark.height < 12) return@runCatching false
    val samples = (0 until 64).map { i ->
        mark.getPixel((2*(i % 8)+1)*mark.width/16,(2*(i / 8)+1)*mark.height/16)
    }
    val informative = samples.withIndex().filter { it.value ushr 24 >= 224 }
    if (informative.size < 22 || informative.map { it.value and 0x00f0f0f0 }.distinct().size < 4) return@runCatching false
    val side = minOf(cover.width, cover.height)
    for (percent in listOf(16, 21, 26, 32)) {
        val longSide = side * percent / 100
        val edge = maxOf(mark.width, mark.height)
        val w = (longSide.toLong() * mark.width / edge).toInt().coerceAtLeast(1)
        val h = (longSide.toLong() * mark.height / edge).toInt().coerceAtLeast(1)
        for (inset in listOf(0, side / 32, side / 16)) for (right in listOf(false, true)) for (bottom in listOf(false, true)) {
            val ox = if (right) cover.width - w - inset else inset
            val oy = if (bottom) cover.height - h - inset else inset
            if (ox < 0 || oy < 0) continue
            val hits = informative.count { (i, p) ->
                val q = cover.getPixel(ox+(2*(i%8)+1)*w/16,oy+(2*(i/8)+1)*h/16)
                q ushr 24 >= 224 && listOf(0,8,16).sumOf { abs((p ushr it and 255) - (q ushr it and 255)) } <= 48
            }
            if (hits * 100 >= informative.size * 94) return@runCatching true
        }
    }
    false
}.getOrDefault(false)
