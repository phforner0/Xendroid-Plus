package xendroid.compose.ui.x360

import android.content.Context
import android.text.format.DateUtils
import xendroid.compose.R
import xendroid.compose.data.Game
import xendroid.compose.ui.library.CoverArt
import xendroid.compose.ui.library.LibraryData
import xendroid.compose.ui.library.LibraryFilter
import xendroid.compose.ui.library.LibrarySort

/** How many games the games channel lines up before "my games" is the way to the rest. */
private const val NXE_GAMES = 24

/**
 * The dashboard's channels as the 2008 one had them: the tiles of [x360Pages] one after another in a
 * row. They are the same tiles, doing the same things; only their order is this dashboard's own (the
 * grid put them where they fit). None is left out: a tile this does not place itself follows the ones
 * it does. The library, which the grid had room for only when it was short, is always on home, and the
 * games channel lines the games up themselves.
 */
internal fun nxePages(
    pages: List<X360Page>,
    context: Context,
    data: LibraryData,
    art: (Game) -> CoverArt,
    a: X360PageActions,
): List<X360Page> {
    val res = context.resources
    val now = System.currentTimeMillis()
    val player = pages.firstOrNull { it.channel == X360Channel.SOCIAL }?.tiles?.firstOrNull { it.look is X360Look.Avatar }
    val mine = pages.firstOrNull { it.channel == X360Channel.GAMES }?.tiles?.firstOrNull { it.key == "games:mine" }

    fun game(g: Game, i: Int): X360TileSpec {
        val line = data.played(g)?.let {
            res.getString(R.string.x360_last_played,
                DateUtils.getRelativeTimeSpanString(it.lastPlayedAt, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString())
        } ?: res.getString(R.string.x360_not_played)
        return X360TileSpec("nxe:game$i", X360Cell(0, 0), X360Look.GameArt(g, art(g), g.name, line),
            onActivate = { a.play(g) }, onDetails = { a.details(g) }, onPin = { a.pin(g) }, selectFirst = true, sound = X360Sound.LAUNCH)
    }

    return pages.map { page ->
        val row = when (page.channel) {
            X360Channel.HOME -> nxeOrder(
                page.tiles, listOf("home:continue", "nxe:player", "home:mine", "home:hero", "home:g*", "home:pins", "home:recent"),
                extra = listOfNotNull(player?.copyAs("nxe:player"), mine?.copyAs("home:mine")),
            )
            X360Channel.SOCIAL -> nxeOrder(page.tiles, listOf("social:me"))
            X360Channel.GAMES -> {
                val order = (data.shown(LibraryFilter.Recent, "") + data.shown(LibraryFilter.Favorites, "") + data.sorted(data.games, LibrarySort.NAME_ASC))
                    .distinctBy { it.stableId }.take(NXE_GAMES)
                nxeOrder(
                    // The grid's own game slots are the same games over again.
                    page.tiles.filter { it.look !is X360Look.GameArt },
                    listOf("games:mine", "games:hero", "nxe:game*", "games:recent", "games:pins", "games:search"),
                    extra = order.mapIndexed { i, g -> game(g, i) },
                )
            }
            else -> page.tiles
        }
        X360Page(page.channel, nxeWithoutRepeats(row))
    }
}

/** [tiles] with [extra] among them, those named in [first] in front in that order ("name*" takes every key that starts so), the rest after as they were. */
internal fun nxeOrder(tiles: List<X360TileSpec>, first: List<String>, extra: List<X360TileSpec> = emptyList()): List<X360TileSpec> {
    val all = (tiles + extra).distinctBy { it.key }
    val placed = first.flatMap { name ->
        if (name.endsWith("*")) all.filter { it.key.startsWith(name.dropLast(1)) } else all.filter { it.key == name }
    }
    return (placed + all).distinctBy { it.key }
}

/** A game stands in a row once, at its first place. */
internal fun nxeWithoutRepeats(tiles: List<X360TileSpec>): List<X360TileSpec> {
    val seen = HashSet<String>()
    return tiles.filter { t -> (t.look as? X360Look.GameArt)?.let { seen.add(it.game.stableId) } ?: true }
}

private fun X360TileSpec.copyAs(key: String) = X360TileSpec(key, cell, look, onActivate, onDetails, onPin, selectFirst, sound)
