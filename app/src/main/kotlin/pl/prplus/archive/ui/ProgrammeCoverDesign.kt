package pl.prplus.archive.ui

import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.PublicRadioArchive
import java.util.Locale

internal enum class CoverMotif { VINYL_PICK, DUB_ECHO, SIGNAL, ORBIT, CROSSING }

internal data class ProgrammeCoverDesign(
    val motif: CoverMotif,
    val palette: Int = 0,
    val mirrored: Boolean = false,
)

/** An edition belongs to an exact programme, not a title, episode or recording URL. */
internal fun programmeCoverDesign(programme: ArchiveId?, title: String): ProgrammeCoverDesign {
    if (programme?.namespace == PublicRadioArchive.NAMESPACE) {
        when (programme.sourceKey) {
            "trojka:9101" -> return ProgrammeCoverDesign(CoverMotif.VINYL_PICK)
            "trojka:11445", "czworka:3960" -> return ProgrammeCoverDesign(CoverMotif.DUB_ECHO)
        }
    }
    val identity = programme?.let { "${it.namespace.value}\u001f${it.sourceKey}" }
        ?: title.trim().lowercase(Locale.ROOT)
    // Mix the nearby numeric keys before choosing palette and silhouette.
    // Otherwise consecutive programme IDs tend to share the same motif.
    val first = identity.hashCode()
    val second = (first xor (first ushr 16)) * 0x85EBCA6B.toInt()
    val third = (second xor (second ushr 13)) * 0xC2B2AE35.toInt()
    val seed = third xor (third ushr 16)
    val motif = when ((seed ushr 8) % 3) {
        0 -> CoverMotif.SIGNAL
        1 -> CoverMotif.ORBIT
        else -> CoverMotif.CROSSING
    }
    return ProgrammeCoverDesign(motif, palette = (seed ushr 1) % 6, mirrored = seed and 1 != 0)
}
