package app.vitune.android.ui.screens.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import app.vitune.android.Database
import app.vitune.android.LocalPlayerServiceBinder
import app.vitune.android.R
import app.vitune.android.models.Lyrics
import app.vitune.android.models.LyricsMode
import app.vitune.android.preferences.PlayerPreferences
import app.vitune.android.query
import app.vitune.android.service.LOCAL_KEY_PREFIX
import app.vitune.android.transaction
import app.vitune.android.ui.components.LocalMenuState
import app.vitune.android.ui.components.themed.CircularProgressIndicator
import app.vitune.android.ui.components.themed.DefaultDialog
import app.vitune.android.ui.components.themed.DialogTextButton
import app.vitune.android.ui.components.themed.Menu
import app.vitune.android.ui.components.themed.MenuEntry
import app.vitune.android.ui.components.themed.SliderDialog
import app.vitune.android.ui.components.themed.TextField
import app.vitune.android.ui.components.themed.TextFieldDialog
import app.vitune.android.ui.components.themed.TextPlaceholder
import app.vitune.android.ui.components.themed.ValueSelectorDialogBody
import app.vitune.android.ui.modifiers.verticalFadingEdge
import app.vitune.android.utils.SynchronizedLyrics
import app.vitune.android.utils.SynchronizedLyricsState
import app.vitune.android.utils.center
import app.vitune.android.utils.color
import app.vitune.android.utils.isInPip
import app.vitune.android.utils.medium
import app.vitune.android.utils.semiBold
import app.vitune.android.utils.toast
import app.vitune.core.ui.LocalAppearance
import app.vitune.core.ui.onOverlay
import app.vitune.core.ui.onOverlayShimmer
import app.vitune.core.ui.overlay
import app.vitune.core.ui.utils.dp
import app.vitune.providers.innertube.Innertube
import app.vitune.providers.innertube.models.bodies.NextBody
import app.vitune.providers.innertube.requests.lyrics
import app.vitune.providers.kugou.KuGou
import app.vitune.providers.lrclib.LrcLib
import app.vitune.providers.lrclib.LrcParser
import app.vitune.providers.lrclib.models.Track
import app.vitune.providers.lrclib.toLrcFile
import app.vitune.providers.wordsync.LyricsCredits
import app.vitune.providers.wordsync.WordLyrics
import app.vitune.providers.wordsync.WordSync
import com.valentinilk.shimmer.shimmer
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.cancellable
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Lyrics run this many ms ahead of the audio. The phone's player reports exactly what you hear,
// while the Mac's sound output reports a little ahead of it, so the phone needs a bigger lead to
// feel the same: words light up just as they're sung rather than a beat after.
private const val UPDATE_DELAY = 250L

/** Lyrics text sizes offered in the lyrics menu (14 is the original size). */
private val LYRICS_SIZES = listOf(
    R.string.lyrics_size_small to 14,
    R.string.lyrics_size_medium to 16,
    R.string.lyrics_size_large to 19,
    R.string.lyrics_size_extra_large to 23
)

@Composable
fun Lyrics(
    mediaId: String,
    isDisplayed: Boolean,
    onDismiss: () -> Unit,
    mediaMetadataProvider: () -> MediaMetadata,
    durationProvider: () -> Long,
    ensureSongInserted: () -> Unit,
    modifier: Modifier = Modifier,
    onMenuLaunch: () -> Unit = { },
    onOpenDialog: (() -> Unit)? = null,
    shouldShowSynchronizedLyrics: Boolean = PlayerPreferences.isShowingSynchronizedLyrics,
    setShouldShowSynchronizedLyrics: (Boolean) -> Unit = {
        PlayerPreferences.isShowingSynchronizedLyrics = it
    },
    shouldKeepScreenAwake: Boolean = PlayerPreferences.lyricsKeepScreenAwake,
    shouldUpdateLyrics: Boolean = true,
    showControls: Boolean = true
) = AnimatedVisibility(
    visible = isDisplayed,
    enter = fadeIn(),
    exit = fadeOut()
) {
    val currentEnsureSongInserted by rememberUpdatedState(ensureSongInserted)
    val currentMediaMetadataProvider by rememberUpdatedState(mediaMetadataProvider)
    val currentDurationProvider by rememberUpdatedState(durationProvider)

    val (colorPalette, typography) = LocalAppearance.current
    val context = LocalContext.current
    val menuState = LocalMenuState.current
    val binder = LocalPlayerServiceBinder.current
    val density = LocalDensity.current
    val view = LocalView.current

    val pip = isInPip()

    var lyrics by remember { mutableStateOf<Lyrics?>(null) }
    // Each song remembers word-by-word, line-by-line or unsynchronized (word-by-word until changed).
    // A song with no timed lyrics at all falls back to unsynchronized unless that was picked on purpose.
    val chosenMode = lyrics?.mode
    val lyricsMode = chosenMode ?: LyricsMode.WORD
    val hasTimedLyrics = lyrics == null || lyrics?.synced?.isNotBlank() == true || lyrics?.word != ""
    @Suppress("NAME_SHADOWING")
    val shouldShowSynchronizedLyrics = lyricsMode != LyricsMode.UNSYNCED && (chosenMode != null || hasTimedLyrics)
    val wordByWord = lyricsMode == LyricsMode.WORD
    val setMode: (Int) -> Unit = { newMode ->
        lyrics?.let { current -> query { Database.upsert(current.copy(mode = newMode)) } }
    }
    var adjustingOffset by remember(mediaId) { mutableStateOf(false) }
    var adjustingGlobalOffset by remember { mutableStateOf(false) }
    // The lyrics menu reopens on the page it was last left on.
    var menuPage by rememberSaveable { mutableIntStateOf(MENU_PAGE_TEXT) }
    val lyricsSize = PlayerPreferences.lyricsTextSize
    val lyricsStyle = typography.xs.copy(fontSize = lyricsSize.sp).center.medium
    val wordLyrics = remember(lyrics?.word, wordByWord) {
        if (wordByWord) WordLyrics.parseYrc(lyrics?.word) else null
    }

    val showSynchronizedLyrics = remember(shouldShowSynchronizedLyrics, lyrics, wordLyrics) {
        shouldShowSynchronizedLyrics && (wordLyrics != null || lyrics?.synced?.isBlank() != true)
    }

    var editing by remember(mediaId, shouldShowSynchronizedLyrics) { mutableStateOf(false) }
    var picking by remember(mediaId, shouldShowSynchronizedLyrics) { mutableStateOf(false) }
    var error by remember(mediaId, shouldShowSynchronizedLyrics) { mutableStateOf(false) }

    val text = remember(lyrics, showSynchronizedLyrics) {
        if (showSynchronizedLyrics) lyrics?.synced else lyrics?.fixed
    }
    var invalidLrc by remember(text) { mutableStateOf(false) }

    DisposableEffect(shouldKeepScreenAwake) {
        view.keepScreenOn = shouldKeepScreenAwake

        onDispose {
            view.keepScreenOn = false
        }
    }

    LaunchedEffect(mediaId, shouldShowSynchronizedLyrics) {
        runCatching {
            withContext(Dispatchers.IO) {
                Database
                    .lyrics(mediaId)
                    .distinctUntilChanged()
                    .cancellable()
                    .collect { currentLyrics ->
                        if (
                            !shouldUpdateLyrics ||
                            (currentLyrics?.fixed != null && currentLyrics.synced != null)
                        ) lyrics = currentLyrics
                        else {
                            val mediaMetadata = currentMediaMetadataProvider()
                            var duration =
                                withContext(Dispatchers.Main) { currentDurationProvider() }

                            while (duration == C.TIME_UNSET) {
                                delay(100.milliseconds)
                                duration =
                                    withContext(Dispatchers.Main) { currentDurationProvider() }
                            }

                            val album = mediaMetadata.albumTitle?.toString()
                            val artist = mediaMetadata.artist?.toString().orEmpty()
                            val title = mediaMetadata.title?.toString().orEmpty().let {
                                if (mediaId.startsWith(LOCAL_KEY_PREFIX)) it
                                    .substringBeforeLast('.')
                                    .trim()
                                else it
                            }

                            lyrics = null
                            error = false

                            val fixed = currentLyrics?.fixed ?: Innertube
                                .lyrics(NextBody(videoId = mediaId))
                                ?.getOrNull()
                                ?: LrcLib.bestLyrics(
                                    artist = artist,
                                    title = title,
                                    duration = duration.milliseconds,
                                    album = album,
                                    synced = false
                                )?.map { it?.text }?.getOrNull()

                            val synced = currentLyrics?.synced ?: LrcLib.bestLyrics(
                                artist = artist,
                                title = title,
                                duration = duration.milliseconds,
                                album = album
                            )?.map { it?.text }?.getOrNull() ?: LrcLib.bestLyrics(
                                artist = artist,
                                title = title.split("(")[0].trim(),
                                duration = duration.milliseconds,
                                album = album
                            )?.map { it?.text }?.getOrNull() ?: KuGou.lyrics(
                                artist = artist,
                                title = title,
                                duration = duration / 1000
                            )?.map { it?.value }?.getOrNull()

                            Lyrics(
                                songId = mediaId,
                                fixed = fixed.orEmpty(),
                                synced = synced.orEmpty(),
                                startTime = currentLyrics?.startTime,
                                word = currentLyrics?.word,
                                mode = currentLyrics?.mode
                            ).also {
                                this@withContext.ensureActive()

                                transaction {
                                    runCatching {
                                        currentEnsureSongInserted()
                                        Database.upsert(it)
                                    }
                                }
                            }
                        }

                        error =
                            (shouldShowSynchronizedLyrics && lyrics?.synced?.isBlank() == true) ||
                            (!shouldShowSynchronizedLyrics && lyrics?.fixed?.isBlank() == true)
                    }
            }
        }.exceptionOrNull()?.let {
            if (it is CancellationException) throw it
            else it.printStackTrace()
        }
    }

    // Word-by-word lyrics come from NetEase, then QQ Music, and are looked up once per song.
    val needsWordLyrics = shouldUpdateLyrics && wordByWord && shouldShowSynchronizedLyrics &&
        lyrics != null && lyrics?.word == null
    LaunchedEffect(mediaId, needsWordLyrics) {
        if (!needsWordLyrics) return@LaunchedEffect
        runCatching {
            withContext(Dispatchers.IO) {
                val mediaMetadata = currentMediaMetadataProvider()
                val duration = withContext(Dispatchers.Main) { currentDurationProvider() }
                val title = mediaMetadata.title?.toString().orEmpty().let {
                    if (mediaId.startsWith(LOCAL_KEY_PREFIX)) it.substringBeforeLast('.').trim() else it
                }
                val result = WordSync.lyrics(
                    title = title,
                    artist = mediaMetadata.artist?.toString().orEmpty(),
                    durationMs = if (duration == C.TIME_UNSET) 0L else duration
                )
                // A network failure leaves it unset so it's tried again next time.
                if (result == null || result.isFailure) return@withContext
                val found = result.getOrNull()?.lyrics?.serialize().orEmpty()
                ensureActive()
                lyrics?.let { current ->
                    transaction {
                        runCatching { Database.upsert(current.copy(word = found)) }
                    }
                }
            }
        }.exceptionOrNull()?.let {
            if (it is CancellationException) throw it
            else it.printStackTrace()
        }
    }

    if (editing) TextFieldDialog(
        hintText = stringResource(R.string.enter_lyrics),
        initialTextInput = (if (shouldShowSynchronizedLyrics) lyrics?.synced else lyrics?.fixed)
            .orEmpty(),
        singleLine = false,
        maxLines = 10,
        isTextInputValid = { true },
        onDismiss = { editing = false },
        onAccept = {
            transaction {
                runCatching {
                    currentEnsureSongInserted()

                    Database.upsert(
                        if (shouldShowSynchronizedLyrics) Lyrics(
                            songId = mediaId,
                            fixed = lyrics?.fixed,
                            synced = it,
                            startTime = lyrics?.startTime,
                            // Your own edit wins over word-by-word lyrics found online
                            word = "",
                            mode = lyrics?.mode
                        ) else Lyrics(
                            songId = mediaId,
                            fixed = it,
                            synced = lyrics?.synced,
                            startTime = lyrics?.startTime,
                            word = lyrics?.word,
                            mode = lyrics?.mode
                        )
                    )
                }
            }
        }
    )

    if (adjustingOffset) LyricsOffsetDialog(
        startTime = lyrics?.startTime ?: 0L,
        currentPosition = { binder?.player?.currentPosition ?: 0L },
        onChange = { newStart ->
            lyrics?.let { query { Database.upsert(it.copy(startTime = newStart)) } }
        },
        onDismiss = { adjustingOffset = false }
    )

    if (adjustingGlobalOffset) LyricsOffsetDialog(
        startTime = PlayerPreferences.lyricsGlobalOffset,
        currentPosition = null,
        onChange = { PlayerPreferences.lyricsGlobalOffset = it },
        onDismiss = { adjustingGlobalOffset = false },
        title = stringResource(R.string.set_lyrics_global_offset)
    )

    if (picking && shouldShowSynchronizedLyrics) {
        var query by rememberSaveable {
            mutableStateOf(
                currentMediaMetadataProvider().title?.toString().orEmpty().let {
                    if (mediaId.startsWith(LOCAL_KEY_PREFIX)) it
                        .substringBeforeLast('.')
                        .trim()
                    else it
                }
            )
        }

        LrcLibSearchDialog(
            query = query,
            setQuery = { query = it },
            onDismiss = { picking = false },
            onPick = {
                runCatching {
                    transaction {
                        Database.upsert(
                            Lyrics(
                                songId = mediaId,
                                fixed = lyrics?.fixed,
                                synced = it.syncedLyrics,
                                // A hand-picked LrcLib track wins over word-by-word lyrics
                                word = "",
                                mode = lyrics?.mode
                            )
                        )
                    }
                }
            }
        )
    }

    BoxWithConstraints(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onDismiss() })
            }
            .fillMaxSize()
            .background(colorPalette.overlay)
    ) {
        val animatedHeight by animateDpAsState(
            targetValue = this.maxHeight, // `this` needed, thanks Android Lint!
            label = ""
        )

        AnimatedVisibility(
            visible = error && !(shouldShowSynchronizedLyrics && wordLyrics != null),
            enter = slideInVertically { -it },
            exit = slideOutVertically { -it },
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            BasicText(
                text = stringResource(
                    if (shouldShowSynchronizedLyrics) R.string.synchronized_lyrics_not_available
                    else R.string.lyrics_not_available
                ),
                style = typography.xs.center.medium.color(colorPalette.onOverlay),
                modifier = Modifier
                    .background(Color.Black.copy(0.4f))
                    .padding(all = 8.dp)
                    .fillMaxWidth(),
                maxLines = if (pip) 1 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis
            )
        }

        AnimatedVisibility(
            visible = !text.isNullOrBlank() && !error && invalidLrc && shouldShowSynchronizedLyrics,
            enter = slideInVertically { -it },
            exit = slideOutVertically { -it },
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            BasicText(
                text = stringResource(R.string.invalid_synchronized_lyrics),
                style = typography.xs.center.medium.color(colorPalette.onOverlay),
                modifier = Modifier
                    .background(Color.Black.copy(0.4f))
                    .padding(all = 8.dp)
                    .fillMaxWidth(),
                maxLines = if (pip) 1 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis
            )
        }

        val lyricsState = rememberSaveable(text, wordLyrics) {
            if (wordLyrics != null) SynchronizedLyricsState(
                sentences = wordLyrics.lines.associate { it.start to it.text },
                offset = 0L
            ) else {
                val file = lyrics?.synced?.takeIf { it.isNotBlank() }?.let {
                    LrcParser.parse(it)?.toLrcFile()
                }

                SynchronizedLyricsState(
                    // Leave out the credit lines lyrics sites put at the top
                    sentences = file?.lines?.let { lines ->
                        LyricsCredits.strip(lines.entries.toList()) { it.value }.associate { it.key to it.value }
                    },
                    offset = file?.offset?.inWholeMilliseconds ?: 0L
                )
            }
        }

        val rawPosition = {
            binder?.player?.let { player ->
                player.currentPosition + UPDATE_DELAY + lyricsState.offset -
                    (lyrics?.startTime ?: 0L) - PlayerPreferences.lyricsGlobalOffset
            } ?: 0L
        }
        // The player only refreshes its position every so often, so reading it each frame gives
        // a position that sits still and then jumps. This clock runs smoothly between those
        // refreshes (like the Mac app) and only snaps to the player after a seek or a pause.
        val clock = remember { LyricsClock() }
        val currentPosition = { clock.position }
        // Updated every tick while word-by-word lyrics are showing, to light up the words.
        var wordPosition by remember { mutableLongStateOf(0L) }

        val synchronizedLyrics = remember(lyricsState) {
            invalidLrc = lyricsState.sentences == null && wordLyrics == null
            lyricsState.sentences?.let {
                SynchronizedLyrics(it.toImmutableMap(), currentPosition)
            }
        }

        // Synced lyrics follow the current line until you scroll them yourself; then a
        // "Back to current line" button appears.
        var followLyrics by remember(mediaId, showSynchronizedLyrics) { mutableStateOf(true) }
        val userScroll = remember(mediaId, showSynchronizedLyrics) {
            object : NestedScrollConnection {
                // Only scrolls made by your finger come through here, not the automatic ones.
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (available.y != 0f) followLyrics = false
                    return Offset.Zero
                }
            }
        }

        AnimatedContent(
            targetState = showSynchronizedLyrics,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = ""
        ) { synchronized ->
            val lazyListState = rememberLazyListState()
            if (synchronized) {
                LaunchedEffect(synchronizedLyrics, density, animatedHeight, followLyrics) {
                    val currentSynchronizedLyrics = synchronizedLyrics ?: return@LaunchedEffect
                    val centerOffset = with(density) { (-animatedHeight / 3).roundToPx() }
                    val tick = {
                        val player = binder?.player
                        clock.tick(
                            raw = rawPosition(),
                            playing = player?.isPlaying == true,
                            speed = player?.playbackParameters?.speed ?: 1f
                        )
                    }
                    tick()
                    currentSynchronizedLyrics.update()
                    if (wordLyrics != null) wordPosition = currentPosition()

                    if (followLyrics) lazyListState.slideToItem(
                        index = currentSynchronizedLyrics.index + 1,
                        offset = centerOffset
                    )

                    // Check every screen frame (like the Mac app) rather than every 50 ms, so lines
                    // change on time and words brighten smoothly instead of in steps.
                    while (true) {
                        withFrameMillis { }
                        tick()
                        if (wordLyrics != null) wordPosition = currentPosition()
                        if (!currentSynchronizedLyrics.update() || !followLyrics) continue

                        // Slide in the background so word highlighting keeps updating meanwhile.
                        launch {
                            lazyListState.slideToItem(
                                index = currentSynchronizedLyrics.index + 1,
                                offset = centerOffset
                            )
                        }
                    }
                }

                if (synchronizedLyrics != null) LazyColumn(
                    state = lazyListState,
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .nestedScroll(userScroll)
                        .verticalFadingEdge()
                        .fillMaxWidth()
                ) {
                    // Just enough room for the first and last lines to reach the reading spot,
                    // so scrolling stops there instead of running into empty space.
                    item(key = "header", contentType = 0) {
                        Spacer(modifier = Modifier.height(maxHeight / 3))
                    }
                    itemsIndexed(
                        items = synchronizedLyrics.sentences.values.toImmutableList()
                    ) { index, sentence ->
                        val color by animateColorAsState(
                            if (index == synchronizedLyrics.index) Color.White
                            else colorPalette.textDisabled
                        )

                        val wordLine = wordLyrics?.lines?.getOrNull(index)
                        if (wordLine != null && index == synchronizedLyrics.index) WordByWordLine(
                            line = wordLine,
                            position = { wordPosition },
                            style = lyricsStyle,
                            sungColor = Color.White,
                            unsungColor = colorPalette.textDisabled,
                            modifier = Modifier.padding(vertical = 4.dp, horizontal = 32.dp)
                        ) else if (sentence.isBlank()) Image(
                            painter = painterResource(R.drawable.musical_notes),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(color),
                            modifier = Modifier
                                .padding(vertical = 4.dp, horizontal = 32.dp)
                                .size(lyricsSize.dp)
                        ) else BasicText(
                            text = sentence,
                            style = lyricsStyle.color(color),
                            modifier = Modifier.padding(vertical = 4.dp, horizontal = 32.dp)
                        )
                    }
                    item(key = "footer", contentType = 0) {
                        Spacer(modifier = Modifier.height(maxHeight * 2 / 3))
                    }
                }
            } else BasicText(
                text = lyrics?.fixed.orEmpty(),
                style = lyricsStyle.color(colorPalette.onOverlay),
                modifier = Modifier
                    .verticalFadingEdge()
                    .verticalScroll(rememberScrollState())
                    .fillMaxWidth()
                    .padding(vertical = maxHeight / 4, horizontal = 32.dp)
            )
        }

        AnimatedVisibility(
            visible = !followLyrics && showSynchronizedLyrics,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White.copy(alpha = 0.18f))
                    .clickable { followLyrics = true }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Image(
                    painter = painterResource(R.drawable.lyrics_sync),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(Color.White),
                    modifier = Modifier.size(16.dp)
                )
                BasicText(
                    text = stringResource(R.string.lyrics_back_to_line),
                    style = typography.xs.semiBold.color(Color.White)
                )
            }
        }

        if (text == null && !error) Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.shimmer()
        ) {
            repeat(4) {
                TextPlaceholder(
                    color = colorPalette.onOverlayShimmer,
                    modifier = Modifier.alpha(1f - it * 0.2f)
                )
            }
        }

        if (showControls) {
            if (onOpenDialog != null) Image(
                painter = painterResource(R.drawable.expand),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colorPalette.onOverlay),
                modifier = Modifier
                    .padding(all = 4.dp)
                    .clickable(
                        indication = ripple(bounded = false),
                        interactionSource = remember { MutableInteractionSource() },
                        onClick = {
                            onOpenDialog()
                        }
                    )
                    .padding(all = 8.dp)
                    .size(20.dp)
                    .align(Alignment.BottomStart)
            )

            Image(
                painter = painterResource(R.drawable.ellipsis_horizontal),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colorPalette.onOverlay),
                modifier = Modifier
                    .padding(all = 4.dp)
                    .clickable(
                        indication = ripple(bounded = false),
                        interactionSource = remember { MutableInteractionSource() },
                        onClick = {
                            onMenuLaunch()
                            menuState.display {
                                Menu {
                                    // The lyrics mode on top, then pages: how the text looks, its
                                    // timing (synced lyrics only) and where the lyrics come from.
                                    LyricsModeRow(
                                        current = when {
                                            !shouldShowSynchronizedLyrics -> LyricsMode.UNSYNCED
                                            wordByWord -> LyricsMode.WORD
                                            else -> LyricsMode.LINE
                                        },
                                        onPick = {
                                            menuState.hide()
                                            setMode(it)
                                        }
                                    )

                                    val pages = if (shouldShowSynchronizedLyrics)
                                        listOf(MENU_PAGE_TEXT, MENU_PAGE_TIMING, MENU_PAGE_LYRICS)
                                    else listOf(MENU_PAGE_TEXT, MENU_PAGE_LYRICS)
                                    val page = menuPage.takeIf { it in pages } ?: MENU_PAGE_TEXT
                                    MenuTabs(
                                        titles = pages.map { MENU_PAGE_TITLES.getValue(it) },
                                        selected = pages.indexOf(page),
                                        onSelect = { menuPage = pages[it] }
                                    )

                                    Column(Modifier.animateContentSize()) {
                                        when (page) {
                                            MENU_PAGE_TEXT -> {
                                                LyricsSizeRow()
                                                if (wordByWord) WordFadeRow()
                                            }

                                            MENU_PAGE_TIMING -> {
                                                OffsetRow(
                                                    label = "This song",
                                                    startTime = lyrics?.startTime ?: 0L,
                                                    onClick = {
                                                        menuState.hide()
                                                        adjustingOffset = true
                                                    }
                                                )
                                                OffsetRow(
                                                    label = "All songs",
                                                    startTime = PlayerPreferences.lyricsGlobalOffset,
                                                    onClick = {
                                                        menuState.hide()
                                                        adjustingGlobalOffset = true
                                                    }
                                                )
                                            }

                                            else -> {
                                                MenuEntry(
                                                    icon = R.drawable.pencil,
                                                    text = stringResource(R.string.edit_lyrics),
                                                    onClick = {
                                                        menuState.hide()
                                                        editing = true
                                                    }
                                                )

                                                MenuEntry(
                                                    icon = R.drawable.sync,
                                                    text = stringResource(R.string.refetch_lyrics),
                                                    enabled = lyrics != null,
                                                    onClick = {
                                                        menuState.hide()

                                                        transaction {
                                                            runCatching {
                                                                currentEnsureSongInserted()

                                                                Database.upsert(
                                                                    if (shouldShowSynchronizedLyrics) Lyrics(
                                                                        songId = mediaId,
                                                                        fixed = lyrics?.fixed,
                                                                        synced = null,
                                                                        word = null,
                                                                        mode = lyrics?.mode
                                                                    ) else Lyrics(
                                                                        songId = mediaId,
                                                                        fixed = null,
                                                                        synced = lyrics?.synced,
                                                                        startTime = lyrics?.startTime,
                                                                        word = lyrics?.word,
                                                                        mode = lyrics?.mode
                                                                    )
                                                                )
                                                            }
                                                        }
                                                    }
                                                )

                                                if (shouldShowSynchronizedLyrics) MenuEntry(
                                                    icon = R.drawable.download,
                                                    text = stringResource(R.string.pick_from_lrclib),
                                                    onClick = {
                                                        menuState.hide()
                                                        picking = true
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    )
                    .padding(all = 8.dp)
                    .size(20.dp)
                    .align(Alignment.BottomEnd)
            )
        }
    }
}

@Composable
fun LrcLibSearchDialog(
    query: String,
    setQuery: (String) -> Unit,
    onDismiss: () -> Unit,
    onPick: (Track) -> Unit,
    modifier: Modifier = Modifier
) = DefaultDialog(
    onDismiss = onDismiss,
    horizontalPadding = 0.dp,
    modifier = modifier
) {
    val [_, typography] = LocalAppearance.current

    val tracks = remember { mutableStateListOf<Track>() }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf(false) }

    LaunchedEffect(query) {
        loading = true
        error = false

        delay(1000.milliseconds)

        LrcLib.lyrics(
            query = query,
            synced = true
        )?.onSuccess { newTracks ->
            tracks.clear()
            tracks.addAll(newTracks.filter { !it.syncedLyrics.isNullOrBlank() })
            loading = false
            error = false
        }?.onFailure {
            loading = false
            error = true
            it.printStackTrace()
        } ?: run { loading = false }
    }

    TextField(
        value = query,
        onValueChange = setQuery,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        maxLines = 1,
        singleLine = true
    )
    Spacer(modifier = Modifier.height(8.dp))

    when {
        loading -> CircularProgressIndicator(
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )

        error || tracks.isEmpty() -> BasicText(
            text = stringResource(R.string.no_lyrics_found),
            style = typography.s.semiBold.center,
            modifier = Modifier
                .padding(all = 24.dp)
                .align(Alignment.CenterHorizontally)
        )

        else -> ValueSelectorDialogBody(
            onDismiss = onDismiss,
            title = stringResource(R.string.choose_lyric_track),
            selectedValue = null,
            values = tracks.toImmutableList(),
            onValueSelect = {
                transaction {
                    onPick(it)
                    onDismiss()
                }
            },
            valueText = {
                "${it.artistName} - ${it.trackName} (${
                    it.duration.seconds.toComponents { minutes, seconds, _ ->
                        "$minutes:${seconds.toString().padStart(2, '0')}"
                    }
                })"
            }
        )
    }
}

/**
 * The line being sung, with each word lighting up as it's reached. The word in progress
 * brightens gradually over its own duration.
 */
@Composable
private fun WordByWordLine(
    line: WordLyrics.Line,
    position: () -> Long,
    style: TextStyle,
    sungColor: Color,
    unsungColor: Color,
    modifier: Modifier = Modifier
) {
    val now = position()
    val fade = PlayerPreferences.lyricsWordFade
    val text = remember(line, now, fade) {
        buildAnnotatedString {
            line.words.forEachIndexed { i, word ->
                val fadeMs = word.duration * fade / 100
                val progress = when {
                    now <= word.start -> 0f
                    now >= word.start + fadeMs || fadeMs <= 0 -> 1f
                    else -> (now - word.start).toFloat() / fadeMs
                }
                val wordText = if (i == 0) word.text.trimStart() else word.text
                withStyle(SpanStyle(color = lerp(unsungColor, sungColor, progress))) {
                    append(if (i == line.words.lastIndex) wordText.trimEnd() else wordText)
                }
            }
        }
    }

    BasicText(
        text = text,
        style = style,
        modifier = modifier
    )
}

/** Three side-by-side buttons for this song's lyrics mode, the current one highlighted. */
@Composable
private fun LyricsModeRow(current: Int, onPick: (Int) -> Unit) {
    val (colorPalette, typography) = LocalAppearance.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp)
    ) {
        listOf(
            LyricsMode.WORD to R.string.lyrics_mode_word_short,
            LyricsMode.LINE to R.string.lyrics_mode_line_short,
            LyricsMode.UNSYNCED to R.string.lyrics_mode_unsynced_short
        ).forEach { (mode, label) ->
            val selected = mode == current
            BasicText(
                text = stringResource(label),
                style = typography.xs.semiBold.center.color(
                    if (selected) colorPalette.onAccent else colorPalette.text
                ),
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (selected) colorPalette.accent else colorPalette.background2)
                    .clickable { onPick(mode) }
                    .padding(vertical = 10.dp)
            )
        }
    }
}

// Pages of the lyrics menu.
private const val MENU_PAGE_TEXT = 0
private const val MENU_PAGE_TIMING = 1
private const val MENU_PAGE_LYRICS = 2
private val MENU_PAGE_TITLES = mapOf(
    MENU_PAGE_TEXT to "Text",
    MENU_PAGE_TIMING to "Timing",
    MENU_PAGE_LYRICS to "Lyrics"
)

/** Tabs inside the lyrics menu: the chosen one is underlined in the accent colour. */
@Composable
private fun MenuTabs(titles: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val (colorPalette, typography) = LocalAppearance.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
    ) {
        Row(Modifier.padding(horizontal = 24.dp)) {
            titles.forEachIndexed { i, title ->
                val on = i == selected
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onSelect(i) }
                        .padding(top = 10.dp)
                ) {
                    BasicText(
                        text = title,
                        style = typography.xs.semiBold.color(
                            if (on) colorPalette.text else colorPalette.textSecondary
                        )
                    )
                    Box(
                        Modifier
                            .padding(top = 8.dp)
                            .fillMaxWidth(0.5f)
                            .height(2.dp)
                            .clip(RoundedCornerShape(1.dp))
                            .background(if (on) colorPalette.accent else Color.Transparent)
                    )
                }
            }
        }
        Box(
            Modifier
                .padding(horizontal = 24.dp)
                .fillMaxWidth()
                .height(1.dp)
                .background(colorPalette.background2)
        )
        Spacer(Modifier.height(4.dp))
    }
}

/** A lyrics offset with its current value; tapping it opens the offset dialog. */
@Composable
private fun OffsetRow(label: String, startTime: Long, onClick: () -> Unit) {
    val (colorPalette, typography) = LocalAppearance.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 12.dp)
    ) {
        BasicText(
            text = label,
            style = typography.s.medium.color(colorPalette.text),
            modifier = Modifier.weight(1f)
        )
        // Same wording as the offset dialog: positive starts the lyrics later.
        BasicText(
            text = when {
                startTime == 0L -> "Normal"
                startTime < 0 -> "%.1f s earlier".format(java.util.Locale.ROOT, -startTime / 1000f)
                else -> "%.1f s later".format(java.util.Locale.ROOT, startTime / 1000f)
            },
            style = typography.xs.semiBold.center.color(colorPalette.text),
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(colorPalette.background2)
                .padding(horizontal = 14.dp, vertical = 8.dp)
        )
    }
}

/** "Text size" with smaller/bigger buttons; changes apply right away and the menu stays open. */
@Composable
private fun LyricsSizeRow() {
    val (colorPalette, typography) = LocalAppearance.current
    val size = PlayerPreferences.lyricsTextSize
    val index = LYRICS_SIZES.indexOfFirst { it.second == size }.coerceAtLeast(0)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp)
    ) {
        BasicText(
            text = stringResource(R.string.lyrics_text_size),
            style = typography.s.medium.color(colorPalette.text),
            modifier = Modifier.weight(1f)
        )
        listOf(-1 to "A−", 1 to "A+").forEachIndexed { i, (step, label) ->
            val target = LYRICS_SIZES.getOrNull(index + step)
            if (i == 1) BasicText(
                text = stringResource(LYRICS_SIZES[index].first),
                style = typography.xs.medium.center.color(colorPalette.textSecondary),
                modifier = Modifier.width(88.dp)
            )
            BasicText(
                text = label,
                style = typography.s.semiBold.center.color(
                    if (target != null) colorPalette.text else colorPalette.textDisabled
                ),
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(colorPalette.background2)
                    .clickable(enabled = target != null) {
                        target?.let { PlayerPreferences.lyricsTextSize = it.second }
                    }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }
    }
}

/** "Word fade": how quickly each word lights up in word-by-word lyrics. */
@Composable
private fun WordFadeRow() {
    val (colorPalette, typography) = LocalAppearance.current
    val fade = PlayerPreferences.lyricsWordFade
    val index = WORD_FADES.indexOfFirst { it.second == fade }.let { if (it < 0) WORD_FADES.lastIndex else it }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp)
    ) {
        BasicText(
            text = "Word fade",
            style = typography.s.medium.color(colorPalette.text),
            modifier = Modifier.weight(1f)
        )
        listOf(-1 to "Faster", 1 to "Slower").forEachIndexed { i, (step, label) ->
            val target = WORD_FADES.getOrNull(index + step)
            if (i == 1) BasicText(
                text = WORD_FADES[index].first,
                style = typography.xs.medium.center.color(colorPalette.textSecondary),
                modifier = Modifier.width(72.dp)
            )
            BasicText(
                text = label,
                style = typography.xs.semiBold.center.color(
                    if (target != null) colorPalette.text else colorPalette.textDisabled
                ),
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(colorPalette.background2)
                    .clickable(enabled = target != null) {
                        target?.let { PlayerPreferences.lyricsWordFade = it.second }
                    }
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            )
        }
    }
}

// Word fade choices: name and how long the fade lasts as a % of the word's sung time.
private val WORD_FADES = listOf("Instant" to 0, "Quick" to 25, "Medium" to 50, "Smooth" to 100)

/**
 * Slides the list so item [index] sits [offset] px into it (negative = further down), even when
 * that item is far off screen; plain animateScrollToItem jumps most of the way in that case.
 */
private suspend fun LazyListState.slideToItem(index: Int, offset: Int) {
    val visible = layoutInfo.visibleItemsInfo
    val target = visible.firstOrNull { it.index == index }
    if (target != null) {
        // Longer trips take longer, so a jump back from far away is an easy glide.
        val distance = (target.offset + offset).toFloat()
        val duration = (450 + kotlin.math.abs(distance) / 2).toInt().coerceAtMost(1100)
        animateScrollBy(distance, tween(duration, easing = FastOutSlowInEasing))
        return
    }
    if (visible.isNotEmpty()) {
        // Guess the distance from the average height of the lines on screen, slide, then settle exactly.
        val average = visible.sumOf { it.size } / visible.size
        val first = visible.first()
        val guess = (index - first.index) * average - (-first.offset) + offset
        animateScrollBy(guess.toFloat(), tween(1100, easing = FastOutSlowInEasing))
    }
    animateScrollToItem(index, offset)
}

/**
 * A playback position that moves every frame. It follows the player's own clock while playing
 * and only jumps back to the player's reported position when the two drift apart (a seek,
 * a pause, a stall), so word-by-word highlighting brightens smoothly.
 */
private class LyricsClock {
    var position = 0L
        private set
    private var anchorPosition = 0L
    private var anchorNanos = 0L
    private var started = false
    private var lastRaw = Long.MIN_VALUE

    fun tick(raw: Long, playing: Boolean, speed: Float) {
        val now = System.nanoTime()
        if (!started || !playing) {
            snap(raw, now)
            started = playing
            lastRaw = raw
            return
        }
        val predicted = anchorPosition + ((now - anchorNanos) / 1_000_000 * speed).toLong()
        val error = raw - predicted
        when {
            kotlin.math.abs(error) > 250 -> snap(raw, now)
            raw != lastRaw -> {
                // A fresh reading from the player: drift gently toward it so we never fall out
                // of step over a long song, without a visible jump.
                anchorPosition += error / 10
                position = predicted + error / 10
            }
            else -> position = predicted
        }
        lastRaw = raw
    }

    private fun snap(raw: Long, now: Long) {
        anchorPosition = raw
        anchorNanos = now
        position = raw
    }
}

/**
 * Moves the lyrics earlier or later. The start offset is where in the song the lyrics begin:
 * positive starts them later, negative (before the song starts) makes them show up earlier.
 * Changes apply right away so you can hear the result while the song plays.
 */
@Composable
private fun LyricsOffsetDialog(
    startTime: Long,
    currentPosition: (() -> Long)?,
    onChange: (Long) -> Unit,
    onDismiss: () -> Unit,
    title: String = stringResource(R.string.set_lyrics_start_offset)
) {
    val (colorPalette, typography) = LocalAppearance.current
    var value by remember { mutableLongStateOf(startTime) }
    val set: (Long) -> Unit = { value = it; onChange(it) }

    SliderDialog(onDismiss = onDismiss, title = title) {
        BasicText(
            text = "%+.1f s".format(java.util.Locale.ROOT, value / 1000f),
            style = typography.xxl.semiBold.center.color(colorPalette.text),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
        )
        BasicText(
            text = stringResource(
                when {
                    value < 0 -> R.string.lyrics_offset_earlier
                    value > 0 -> R.string.lyrics_offset_later
                    else -> R.string.lyrics_offset_none
                }
            ),
            style = typography.xs.medium.center.color(colorPalette.textSecondary),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 4.dp)
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 12.dp)
        ) {
            listOf(-1000L to "−1s", -100L to "−0.1s", 100L to "+0.1s", 1000L to "+1s").forEach { (step, label) ->
                BasicText(
                    text = label,
                    style = typography.xs.semiBold.center.color(colorPalette.text),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(colorPalette.background2)
                        .clickable { set(value + step) }
                        .padding(vertical = 10.dp)
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 16.dp)
        ) {
            // "Use current time" only makes sense for one song.
            if (currentPosition != null) DialogTextButton(
                text = stringResource(R.string.lyrics_offset_use_current),
                onClick = { set(currentPosition()) }
            )
            DialogTextButton(
                text = stringResource(R.string.reset),
                onClick = { set(0L) }
            )
        }
    }
}
