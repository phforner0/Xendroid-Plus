package xendroid.compose.ui.library

import androidx.compose.ui.res.pluralStringResource
import xendroid.compose.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import xendroid.compose.sessions.RunEventLog
import xendroid.compose.sessions.describeEvent
import xendroid.compose.ui.design.XdAlertDialog

/** The last run's flight recorder (C01): host events in order, as last saved by the game process. */
@Composable
fun RunTimelineDialog(log: RunEventLog, onDismiss: () -> Unit) {
    XdAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.lib_timeline)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (log.dropped > 0) Text(pluralStringResource(R.plurals.timeline_dropped, log.dropped, log.dropped), style = MaterialTheme.typography.bodySmall)
                log.events.forEach { Text(describeEvent(it), style = MaterialTheme.typography.bodySmall) }
                Text(stringResource(R.string.timeline_note),
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } },
    )
}
