package app.vitune.android.ui.screens.builtinplaylist

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.unit.dp
import app.vitune.android.Database
import app.vitune.android.LocalPlayerAwareWindowInsets
import app.vitune.android.LocalPlayerServiceBinder
import app.vitune.android.R
import app.vitune.android.models.Song
import app.vitune.android.models.ArtistWithPlayTime
import app.vitune.android.preferences.DataPreferences
import app.vitune.android.ui.components.LocalMenuState
import app.vitune.android.ui.components.themed.FloatingActionsContainerWithScrollToTop
import app.vitune.android.ui.components.themed.Header
import app.vitune.android.ui.components.themed.InHistoryMediaItemMenu
import app.vitune.android.ui.components.themed.NonQueuedMediaItemMenu
import app.vitune.android.ui.components.themed.SecondaryTextButton
import app.vitune.android.ui.components.themed.ValueSelectorDialog
import app.vitune.android.ui.items.ArtistItem
import app.vitune.android.ui.items.SongItem
import app.vitune.android.ui.screens.artistRoute
import app.vitune.android.ui.screens.home.HeaderSongSortBy
import app.vitune.android.utils.PlaylistDownloadIcon
import app.vitune.android.utils.asMediaItem
import app.vitune.android.utils.enqueue
import app.vitune.android.utils.forcePlayAtIndex
import app.vitune.android.utils.forcePlayFromBeginning
import app.vitune.android.utils.formatListeningTime
import app.vitune.android.utils.medium
import app.vitune.android.utils.secondary
import app.vitune.android.utils.semiBold
import app.vitune.android.utils.playingSong
import app.vitune.compose.persist.persistList
import app.vitune.core.data.enums.BuiltInPlaylist
import app.vitune.core.data.enums.SongSortBy
import app.vitune.core.data.enums.SortOrder
import app.vitune.core.ui.Dimensions
import app.vitune.core.ui.LocalAppearance
import app.vitune.core.ui.utils.enumSaver
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.cancellable
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
fun BuiltInPlaylistSongs(
    builtInPlaylist: BuiltInPlaylist,
    modifier: Modifier = Modifier
) = with(DataPreferences) {
    val (colorPalette, typography) = LocalAppearance.current
    val binder = LocalPlayerServiceBinder.current
    val menuState = LocalMenuState.current

    var songs by persistList<Song>("${builtInPlaylist.name}/songs")

    // Listening time per song id, only filled for the "My top" playlist
    var playTimes by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }

    // Total listening time for the "My top" playlist's period (like the Mac app's line)
    var totalPlayTime by remember { mutableStateOf(0L) }

    if (builtInPlaylist == BuiltInPlaylist.Top) LaunchedEffect(Unit) {
        topListPeriodProperty.stateFlow.flatMapLatest { period ->
            if (period.duration == null) Database.totalPlayTimeMs()
            else Database.totalPlayTimeMs(period = period.duration.inWholeMilliseconds)
        }.distinctUntilChanged().collect { totalPlayTime = it }
    }

    // "My top" can also list your top artists (collaborations count for every artist on them)
    var showArtists by rememberSaveable { mutableStateOf(false) }
    var topArtists by persistList<ArtistWithPlayTime>("${builtInPlaylist.name}/artists")

    if (builtInPlaylist == BuiltInPlaylist.Top) LaunchedEffect(Unit) {
        combine(
            flow = topListPeriodProperty.stateFlow,
            flow2 = topListLengthProperty.stateFlow
        ) { period, length -> period to length }.flatMapLatest { [period, length] ->
            if (period.duration == null) Database.topArtists(limit = length)
            else Database.topArtists(limit = length, period = period.duration.inWholeMilliseconds)
        }.distinctUntilChanged().collect { topArtists = it.toImmutableList() }
    }

    var sortBy by rememberSaveable(stateSaver = enumSaver()) { mutableStateOf(SongSortBy.DateAdded) }
    var sortOrder by rememberSaveable(stateSaver = enumSaver()) { mutableStateOf(SortOrder.Descending) }

    LaunchedEffect(binder, sortBy, sortOrder) {
        when (builtInPlaylist) {
            BuiltInPlaylist.Favorites -> Database.favorites(
                sortBy = sortBy,
                sortOrder = sortOrder
            )

            BuiltInPlaylist.Offline ->
                Database
                    .songsWithContentLength(
                        sortBy = sortBy,
                        sortOrder = sortOrder
                    )
                    .map { songs ->
                        songs.filter { binder?.isCached(it) ?: false }.map { it.song }
                    }

            BuiltInPlaylist.Top -> combine(
                flow = topListPeriodProperty.stateFlow,
                flow2 = topListLengthProperty.stateFlow
            ) { period, length -> period to length }.flatMapLatest { [period, length] ->
                if (period.duration == null) Database
                    .songsByPlayTimeDesc(limit = length)
                    .distinctUntilChanged()
                    .cancellable()
                    .onEach { list ->
                        playTimes = list.associate { it.id to it.totalPlayTimeMs }
                    }
                else Database
                    .trendingWithPlayTime(
                        limit = length,
                        period = period.duration.inWholeMilliseconds
                    )
                    .distinctUntilChanged()
                    .cancellable()
                    .onEach { list ->
                        playTimes = list.associate { it.song.id to it.playTimeMs }
                    }
                    .map { list -> list.map { it.song } }
            }

            BuiltInPlaylist.History -> Database.history()
        }.collect { songs = it.toImmutableList() }
    }

    val lazyListState = rememberLazyListState()

    val [currentMediaId, playing] = playingSong(binder)

    Box(modifier = modifier) {
        LazyColumn(
            state = lazyListState,
            contentPadding = LocalPlayerAwareWindowInsets.current
                .only(WindowInsetsSides.Vertical + WindowInsetsSides.End)
                .asPaddingValues(),
            modifier = Modifier
                .background(colorPalette.background0)
                .fillMaxSize()
        ) {
            item(
                key = "header",
                contentType = 0
            ) {
                Header(
                    title = when (builtInPlaylist) {
                        BuiltInPlaylist.Favorites -> stringResource(R.string.favorites)

                        BuiltInPlaylist.Offline -> stringResource(R.string.offline)

                        BuiltInPlaylist.Top -> stringResource(
                            R.string.format_my_top_playlist,
                            topListLength
                        )

                        BuiltInPlaylist.History -> stringResource(R.string.history)
                    },
                    modifier = Modifier.padding(bottom = 8.dp)
                ) {
                    SecondaryTextButton(
                        text = stringResource(R.string.enqueue),
                        enabled = songs.isNotEmpty(),
                        onClick = {
                            binder?.player?.enqueue(songs.map(Song::asMediaItem))
                        }
                    )

                    Spacer(modifier = Modifier.weight(1f))

                    if (builtInPlaylist != BuiltInPlaylist.Offline) PlaylistDownloadIcon(
                        songs = songs.map(Song::asMediaItem).toImmutableList()
                    )

                    if (builtInPlaylist.sortable) HeaderSongSortBy(
                        sortBy = sortBy,
                        setSortBy = { sortBy = it },
                        sortOrder = sortOrder,
                        setSortOrder = { sortOrder = it }
                    )

                    if (builtInPlaylist == BuiltInPlaylist.Top) {
                        var dialogShowing by rememberSaveable { mutableStateOf(false) }

                        SecondaryTextButton(
                            text = topListPeriod.displayName(),
                            onClick = { dialogShowing = true }
                        )

                        if (dialogShowing) ValueSelectorDialog(
                            onDismiss = { dialogShowing = false },
                            title = stringResource(
                                R.string.format_view_top_of_header,
                                topListLength
                            ),
                            selectedValue = topListPeriod,
                            values = DataPreferences.TopListPeriod.entries.toImmutableList(),
                            onValueSelect = { topListPeriod = it },
                            valueText = { it.displayName() }
                        )
                    }
                }
            }

            if (builtInPlaylist == BuiltInPlaylist.Top && songs.isNotEmpty()) item(
                key = "total",
                contentType = 1
            ) {
                val time = formatListeningTime(totalPlayTime)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp)
                ) {
                    BasicText(
                        text = if (topListPeriod.duration == null)
                            stringResource(R.string.format_listened_total, time)
                        else stringResource(
                            R.string.format_listened_in_period,
                            time,
                            topListPeriod.displayName().lowercase()
                        ),
                        style = typography.xs.secondary.semiBold,
                        maxLines = 1,
                        modifier = Modifier.weight(1f)
                    )

                    SecondaryTextButton(
                        text = stringResource(if (showArtists) R.string.show_songs else R.string.show_artists),
                        onClick = { showArtists = !showArtists }
                    )
                }
            }

            if (builtInPlaylist == BuiltInPlaylist.Top && showArtists) itemsIndexed(
                items = topArtists,
                key = { _, item -> "artist/${item.artist.id}" },
                contentType = { _, _ -> "artist" }
            ) { index, item ->
                val songCount = pluralStringResource(
                    R.plurals.song_count_plural,
                    item.songCount,
                    item.songCount
                )

                ArtistItem(
                    thumbnailUrl = item.artist.thumbnailUrl ?: item.songThumbnailUrl,
                    name = "${index + 1}. ${item.artist.name ?: stringResource(R.string.unknown)}",
                    subscribersCount = "${formatListeningTime(item.playTimeMs)} • $songCount",
                    thumbnailSize = Dimensions.thumbnails.song,
                    modifier = Modifier
                        .clickable { artistRoute.global(item.artist.id) }
                        .animateItem()
                )
            }

            if (!(builtInPlaylist == BuiltInPlaylist.Top && showArtists)) itemsIndexed(
                items = songs,
                key = { _, song -> song.id },
                contentType = { _, song -> song }
            ) { index, song ->
                val listeningTime = if (builtInPlaylist == BuiltInPlaylist.Top)
                    playTimes[song.id]?.let(::formatListeningTime)
                else null

                SongItem(
                    modifier = Modifier
                        .combinedClickable(
                            onLongClick = {
                                menuState.display {
                                    when (builtInPlaylist) {
                                        BuiltInPlaylist.Offline -> InHistoryMediaItemMenu(
                                            song = song,
                                            onDismiss = menuState::hide
                                        )

                                        BuiltInPlaylist.Favorites,
                                        BuiltInPlaylist.Top,
                                        BuiltInPlaylist.History -> NonQueuedMediaItemMenu(
                                            mediaItem = song.asMediaItem,
                                            onDismiss = menuState::hide
                                        )
                                    }
                                }
                            },
                            onClick = {
                                binder?.stopRadio()
                                binder?.player?.forcePlayAtIndex(
                                    items = songs.map(Song::asMediaItem),
                                    index = index
                                )
                            }
                        )
                        .animateItem(),
                    song = song,
                    index = if (builtInPlaylist == BuiltInPlaylist.Top) index else null,
                    trailingContent = listeningTime?.let { text ->
                        @Composable {
                            BasicText(
                                text = text,
                                style = typography.xxs.secondary.medium,
                                maxLines = 1
                            )
                        }
                    },
                    thumbnailSize = Dimensions.thumbnails.song,
                    isPlaying = playing && currentMediaId == song.id
                )
            }
        }

        FloatingActionsContainerWithScrollToTop(
            lazyListState = lazyListState,
            icon = R.drawable.shuffle,
            onClick = {
                if (songs.isEmpty()) return@FloatingActionsContainerWithScrollToTop
                binder?.stopRadio()
                binder?.player?.forcePlayFromBeginning(
                    songs.shuffled().map(Song::asMediaItem)
                )
            }
        )
    }
}
