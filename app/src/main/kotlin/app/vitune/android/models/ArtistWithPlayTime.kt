package app.vitune.android.models

import androidx.compose.runtime.Immutable
import androidx.room.Embedded

/**
 * An artist with how long you listened to them. A song with several credited artists
 * counts in full for each of them.
 */
@Immutable
data class ArtistWithPlayTime(
    @Embedded val artist: Artist,
    val playTimeMs: Long,
    val songCount: Int,
    /** Artwork of the artist's most listened song, for artists whose page was never opened. */
    val songThumbnailUrl: String?
)
