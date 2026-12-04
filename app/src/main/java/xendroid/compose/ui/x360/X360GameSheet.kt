package xendroid.compose.ui.x360

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import xendroid.compose.R
import xendroid.compose.data.CoverStore
import xendroid.compose.data.Game
import xendroid.compose.ui.design.XdIcons
import xendroid.compose.ui.design.XdMenuItem
import xendroid.compose.ui.design.XdSheet

/**
 * A game's options on the dashboard (X, or a long press, on any game): play, its details, pin, and
 * its art (box art and hero: [X360GameArt]).
 */
@Composable
internal fun X360GameSheet(
    game: Game,
    pinned: Boolean,
    onPlay: () -> Unit,
    onDetails: () -> Unit,
    onPin: () -> Unit,
    onArt: () -> Unit,
    onDismiss: () -> Unit,
) {
    val hasId = remember(game.titleId) { CoverStore.normalize(game.titleId) != null }
    var leaving by remember { mutableStateOf(false) }
    fun then(action: () -> Unit) {
        if (leaving) return
        leaving = true
        onDismiss()
        action()
    }
    XdSheet(onDismiss = onDismiss, title = game.name) {
        Column {
            XdMenuItem(stringResource(R.string.x360_play), { then(onPlay) }, icon = XdIcons.play)
            XdMenuItem(stringResource(R.string.x360_details), { then(onDetails) }, icon = XdIcons.info)
            XdMenuItem(stringResource(if (pinned) R.string.x360_unpin else R.string.x360_pin), { then(onPin) }, icon = XdIcons.pin)
            if (hasId) XdMenuItem(stringResource(R.string.x360_art_item), { then(onArt) }, icon = XdIcons.image,
                subtitle = stringResource(R.string.x360_art_item_sub))
        }
    }
}
