package com.openkaraoke.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openkaraoke.catalog.LocalSongRef
import com.openkaraoke.model.Song
import com.openkaraoke.room.RoomManager
import com.openkaraoke.ui.theme.Space
import com.openkaraoke.ui.theme.StagePalette
import com.openkaraoke.youtube.YouTubeApi

/**
 * Search + results, shared by the host console and the guest phone.
 *
 * Behaviour kept from the old version (it was right): direct YouTube links resolve
 * without a key, and a key-less install still shows sample tracks so a party can start.
 *
 * Redesigned:
 *  - the loading state is a skeleton in the shape of the results, not a spinner that
 *    blanks the screen;
 *  - "no matches" is its own state with advice, not an empty list that looks broken;
 *  - rows are flat list rows with a hairline, not bordered cards inside a column;
 *  - the add button reports state with a check *and* the word "Added".
 */
@Composable
fun SongSearchPanel(
    query: String,
    onQueryChange: (String) -> Unit,
    results: List<Song>,
    isSearching: Boolean,
    errorMessage: String?,
    hasYouTubeApiKey: Boolean,
    onSearch: (String) -> Unit,
    /** Runs the explicit YouTube backup for [query]; hidden when the caller omits it. */
    onSearchYouTube: (String) -> Unit = {},
    onAddSong: (Song) -> Unit,
    /** Where the search runs ("with the host's keys", "with this phone's keys"), or blank. */
    helperNote: String = "",
    /** Songs currently queued; negative hides the hint. A full queue is a state the
     * user must be able to see *before* tapping Add, not infer from silence. */
    queueCount: Int = -1,
    modifier: Modifier = Modifier,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val recentlyAddedIds = remember { mutableStateListOf<String>() }

    // The YouTube backup button only appears once a search has actually run for the
    // query on screen — never while the user is still typing.
    val searchedQuery = remember { mutableStateOf<String?>(null) }

    // One merged list in (the host splices the catalog in front of YouTube), two
    // audiences out: local: rows are the catalog section, everything else is
    // YouTube - which always sits at the bottom.
    val localResults = results.filter { it.videoId.startsWith(LocalSongRef.PREFIX) }
    val youtubeResults = results.filterNot { it.videoId.startsWith(LocalSongRef.PREFIX) }

    Column(modifier = modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = {
                Text("Song title, artist, or a YouTube link")
            },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear the search")
                        }
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(8.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = {
                    keyboard?.hide()
                    if (query.isNotBlank()) {
                        searchedQuery.value = query
                        onSearch(query)
                    }
                }
            ),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(Space.sm))

        Row(verticalAlignment = Alignment.CenterVertically) {
            PrimaryAction(
                label = if (isSearching) "Searching…" else "Search",
                onClick = {
                    keyboard?.hide()
                    searchedQuery.value = query
                    onSearch(query)
                },
                enabled = query.isNotBlank(),
                loading = isSearching,
                modifier = Modifier.weight(1f)
            )
        }

        // The explicit YouTube backup: appears only after a search has run for the
        // query on screen. Keyless rooms still see it — tapping it says plainly that
        // no key is configured, which is the honest answer for a catalog-only setup.
        if (!isSearching && query.isNotBlank() && searchedQuery.value == query) {
            Spacer(Modifier.height(Space.xs))
            OutlinedButton(
                onClick = {
                    keyboard?.hide()
                    searchedQuery.value = query
                    onSearchYouTube(query)
                },
                enabled = !isSearching,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Search on YouTube instead")
            }
        }

        if (helperNote.isNotBlank()) {
            Spacer(Modifier.height(Space.xs))
            Text(
                text = helperNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (queueCount >= 0) {
            Spacer(Modifier.height(Space.xs))
            val full = queueCount >= RoomManager.MAX_QUEUE
            Text(
                text = if (full) {
                    "Queue full — all ${RoomManager.MAX_QUEUE} slots used. Remove a song before adding more."
                } else {
                    "$queueCount of ${RoomManager.MAX_QUEUE} songs queued"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (full) StagePalette.Amber else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (!hasYouTubeApiKey) {
            Spacer(Modifier.height(Space.sm))
            Text(
                text = "No YouTube key set, so the YouTube backup is off. Catalog search, " +
                    "browsing, and pasted links still work. Add a key in Settings.",
                style = MaterialTheme.typography.bodySmall,
                color = StagePalette.Amber
            )
        }

        if (!errorMessage.isNullOrBlank()) {
            Spacer(Modifier.height(Space.sm))
            ErrorState(
                title = "Search failed",
                body = errorMessage,
                retryLabel = "Search again",
                onRetry = if (query.isNotBlank()) ({ onSearch(query) }) else null
            )
        }

        Spacer(Modifier.height(Space.md))

        when {
            isSearching -> ListSkeleton(rows = 4, modifier = Modifier.padding(horizontal = Space.xs))

            results.isEmpty() && errorMessage.isNullOrBlank() && query.isBlank() -> {
                SectionLabel("Popular karaoke picks")
                Spacer(Modifier.height(Space.sm))
                SongList(
                    songs = YouTubeApi.sampleKaraokeSongs,
                    addedIds = recentlyAddedIds,
                    onAdd = { song ->
                        if (!recentlyAddedIds.contains(song.videoId)) recentlyAddedIds.add(song.videoId)
                        onAddSong(song)
                    }
                )
            }

            results.isEmpty() && errorMessage.isNullOrBlank() -> EmptyState(
                title = "Nothing matched \"$query\"",
                body = "Nothing in the room's catalog matched. Try the title without the " +
                    "artist, add \"karaoke\", or tap Search on YouTube instead.",
                actionLabel = "Search the sample tracks",
                onAction = { onQueryChange("") },
                icon = {
                    Icon(
                        imageVector = Icons.Default.SearchOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(26.dp)
                    )
                }
            )

            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(Space.xs),
                contentPadding = PaddingValues(bottom = Space.xl)
            ) {
                if (localResults.isEmpty()) {
                    item(key = "no-local") {
                        Text(
                            text = "No match in your catalog",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = Space.xs)
                        )
                    }
                } else {
                    item(key = "local-header") {
                        Column {
                            SectionLabel("In your catalog (${localResults.size})")
                            Spacer(Modifier.height(Space.sm))
                        }
                    }
                    items(localResults, key = { it.videoId }) { song ->
                        SongRow(
                            song = song,
                            added = recentlyAddedIds.contains(song.videoId),
                            onAdd = {
                                if (!recentlyAddedIds.contains(song.videoId)) {
                                    recentlyAddedIds.add(song.videoId)
                                }
                                onAddSong(song)
                            }
                        )
                    }
                }

                if (youtubeResults.isNotEmpty()) {
                    item(key = "yt-header") {
                        Column {
                            Spacer(Modifier.height(Space.md))
                            SectionLabel(
                                if (localResults.isNotEmpty()) {
                                    "YouTube (${youtubeResults.size})"
                                } else {
                                    "${youtubeResults.size} result" +
                                        if (youtubeResults.size == 1) "" else "s"
                                }
                            )
                            Spacer(Modifier.height(Space.sm))
                        }
                    }
                    items(youtubeResults, key = { "yt:${it.videoId}" }) { song ->
                        SongRow(
                            song = song,
                            added = recentlyAddedIds.contains(song.videoId),
                            onAdd = {
                                if (!recentlyAddedIds.contains(song.videoId)) {
                                    recentlyAddedIds.add(song.videoId)
                                }
                                onAddSong(song)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SongList(
    songs: List<Song>,
    addedIds: List<String>,
    onAdd: (Song) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
        contentPadding = PaddingValues(bottom = Space.xl)
    ) {
        items(songs, key = { it.videoId }) { song ->
            SongRow(
                song = song,
                added = addedIds.contains(song.videoId),
                onAdd = { onAdd(song) }
            )
        }
    }
}

@Composable
private fun SongRow(song: Song, added: Boolean, onAdd: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SongThumbnail(
            url = song.thumbnailUrl,
            contentDescription = null,
            modifier = Modifier.size(width = 72.dp, height = 54.dp)
        )
        Spacer(Modifier.width(Space.md))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = song.channel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(Space.sm))
        TextButton(
            onClick = onAdd,
            enabled = !added,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .semantics { contentDescription = if (added) "${song.title} is in the queue" else "Add ${song.title} to the queue" }
        ) {
            if (added) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = StagePalette.Emerald,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(Space.xs))
                Text("Added", color = StagePalette.Emerald)
            } else {
                Text("Add")
            }
        }
    }
}
