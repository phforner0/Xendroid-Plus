package xendroid.compose.ui.x360

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import xendroid.compose.R
import xendroid.compose.ui.design.LocalXdToast
import xendroid.compose.ui.design.Xd
import xendroid.compose.ui.design.XdButton
import xendroid.compose.ui.design.XdButtonKind
import xendroid.compose.ui.design.XdButtonSize
import xendroid.compose.ui.design.XdIcons
import xendroid.compose.ui.design.XdSheet
import xendroid.compose.ui.design.XdText
import xendroid.compose.ui.design.xdRound

/**
 * Making a dashboard tile your own (X, or a long press, on one of the app's tiles): a picture of
 * yours to fill it and a name of yours for it. Its action stays the same; Reset gives it back the
 * dashboard's own look. After DashX360's tile customization by ZivvoZ.
 */
@Composable
internal fun X360TileSheet(spec: X360TileSpec, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val toast = LocalXdToast.current
    val scope = rememberCoroutineScope()
    val look = spec.look as? X360Look.Action ?: return
    val revision = X360Custom.revision
    val image = remember(revision) { X360Custom.tileImage(context, spec.key) }
    var title by remember { mutableStateOf(X360Custom.tileTitle(context, spec.key) ?: "") }
    var busy by remember { mutableStateOf(false) }
    // The console's keyboard is up, typing the name.
    var typing by remember { mutableStateOf(false) }
    val sound = LocalX360Sound.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val result = X360Custom.importTileImage(context, spec.key, uri)
            busy = false
            if (result != X360Custom.Result.OK) toast.show(context.getString(
                if (result == X360Custom.Result.TOO_BIG) R.string.x360_tile_too_big else R.string.x360_custom_failed,
            ))
        }
    }
    XdSheet(
        onDismiss = {
            X360Custom.setTileTitle(context, spec.key, title)
            onDismiss()
        },
        title = stringResource(R.string.x360_tile_title, look.label),
        subtitle = stringResource(R.string.x360_tile_sub),
    ) {
        // How it will look.
        Box(Modifier.fillMaxWidth().height(150.dp).background(look.color)) {
            if (image != null) AsyncImage(image, null, Modifier.fillMaxWidth().height(150.dp), contentScale = ContentScale.Crop)
            Text(
                title.ifBlank { look.label }, style = XdText.h2, color = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(12.dp),
            )
        }
        NameField(title, placeholder = look.label) { sound(X360Sound.OPEN); typing = true }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            XdButton(
                stringResource(if (busy) R.string.x360_custom_importing else R.string.x360_tile_picture),
                { pick.launch(arrayOf("image/*")) }, kind = XdButtonKind.PRIMARY, size = XdButtonSize.SM, enabled = !busy,
            )
            XdButton(stringResource(R.string.x360_tile_reset), {
                X360Custom.clearTile(context, spec.key)
                title = ""
            }, size = XdButtonSize.SM, enabled = !busy)
            XdButton(stringResource(R.string.x360_tile_done), {
                X360Custom.setTileTitle(context, spec.key, title)
                onDismiss()
            }, size = XdButtonSize.SM)
        }
    }
    if (typing) X360KeyboardDialog(
        text = title,
        onText = { sound(X360Sound.KEY); title = it.take(TITLE_MAX) },
        onClose = { sound(X360Sound.CLOSE); typing = false },
        prompt = stringResource(R.string.x360_tile_name_prompt),
        maxLength = TITLE_MAX,
    )
}

private const val TITLE_MAX = 40

/**
 * The tile's name, shown as a field: A or a tap opens the console's keyboard to type it (an input
 * field here brought up Android's own keyboard, which took the screen and scrolled the sheet).
 */
@Composable
private fun NameField(value: String, placeholder: String, onOpen: () -> Unit) {
    val c = Xd.colors
    var focused by remember { mutableStateOf(false) }
    val shape = xdRound(12.dp)
    Row(
        Modifier.fillMaxWidth().height(38.dp)
            .onFocusChanged { focused = it.isFocused }
            .clip(shape)
            // White with a fine edge on the sheet's light band; the green edge while focused.
            .background(c.s1)
            .border(if (focused) 1.5.dp else 1.dp, if (focused) c.acc else c.line2, shape)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(XdIcons.keyboard, null, Modifier.size(17.dp), tint = c.fg3)
        Text(
            value.ifEmpty { placeholder }, style = XdText.body, color = if (value.isEmpty()) c.fg3 else c.fg,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
    }
}
