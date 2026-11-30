package pl.prplus.archive.catalog

/**
 * Station identities, not titles or programme IDs. Publisher-declared image
 * URLs observed on 2026-11-29; see docs/ARTWORK.md for provenance. A fixed
 * table avoids extra metadata requests at startup and arbitrary image proxies.
 */
internal object PublicStationLogos {
    private const val PREFIX = "pr-station-logo:"
    private val urls = mapOf(
        "jedynka" to "https://static.prsa.pl/images/61420846-bf36-42d5-9ebd-bf9ab9a733fb.webp?format=120",
        "dwojka" to "https://static.prsa.pl/images/9a98d97e-ec57-4bf3-bf76-ff9d4fc5830b.webp?format=120",
        "trojka" to "https://static.prsa.pl/images/f8229d84-643a-4b18-823f-72cbc5cef0f5.webp?format=120",
        "czworka" to "https://static.prsa.pl/images/4ebc48da-9dda-44b7-9084-5c7554cc09d3.webp?format=120",
        "pr24" to "https://static.prsa.pl/images/8bd86be6-544b-4be5-8887-1799d950755f.webp?format=200",
        "dzieci" to "https://static.prsa.pl/6c78ae7c-7fac-4a8e-b2bf-d322c942d39b.file",
        "chopin" to "https://reklama.polskieradio.pl/_next/image?q=75&url=%2F_next%2Fstatic%2Fmedia%2Fchopin-c.603f3efe.png&w=256",
    )

    fun isAssetUrl(url: String): Boolean = url in urls.values

    fun brandingKey(reference: String): String? =
        reference.takeIf { url(it) != null }?.removePrefix(PREFIX)?.takeIf(PublicStationBranding::supports)

    fun reference(id: ArchiveId): String? =
        if (id.namespace == PublicRadioArchive.NAMESPACE && id.sourceKey in urls) PREFIX + id.sourceKey else null

    // Exact constant lookup only, including the single observed Chopin URL.
    // No user- or page-supplied proxy arguments, hosts, paths or query strings.
    fun url(reference: String): String? =
        if (reference.startsWith(PREFIX)) urls[reference.removePrefix(PREFIX)] else null
}
