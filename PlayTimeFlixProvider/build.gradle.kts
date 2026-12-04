version = 1

cloudstream {
    description = "PlayTime Flix (flix.playtimebd.live) — Movies & TV Series VOD provider"
    language = "en"
    authors = listOf("PlayTimeBD")

    /**
     * Status int:
     * 0: Down
     * 1: Ok
     * 2: Slow
     * 3: Beta-only
     */
    status = 1

    tvTypes = listOf(
        "Movie",
        "TvSeries",
    )

    iconUrl = "https://www.google.com/s2/favicons?domain=playtimebd.live&sz=%size%"

    isCrossPlatform = true
}
