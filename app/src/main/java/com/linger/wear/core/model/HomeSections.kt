package com.linger.wear.core.model

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.linger.wear.R

@Immutable
data class HomeSection(
    val id: String,
    @StringRes val titleRes: Int,
)

object HomeSections {
    val Favorites = HomeSection("favorites", R.string.section_favorites)
    val Playlists = HomeSection("playlists", R.string.section_playlists)
    val Cached = HomeSection("cached", R.string.section_cached)
    val Downloaded = HomeSection("downloaded", R.string.section_downloaded)
    val Songs = HomeSection("songs", R.string.section_songs)
    val Albums = HomeSection("albums", R.string.section_albums)
    val Artists = HomeSection("artists", R.string.section_artists)
    val Genres = HomeSection("genres", R.string.section_genres)

    val all = listOf(Favorites, Playlists, Cached, Downloaded, Songs, Albums, Artists, Genres)
    val defaultOrder = all.map { it.id }

    fun byId(id: String): HomeSection? = all.firstOrNull { it.id == id }
}
