package xendroid.compose.ui.library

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
import xendroid.compose.sessions.RunReport
import xendroid.compose.sessions.RunReports
import xendroid.compose.ui.design.XdAlertDialog

/** C06: the user sees what a run report contains before anything leaves the device. */
@Composable
fun RunReportDialog(report: RunReport, busy: Boolean, onShare: () -> Unit, onDismiss: () -> Unit) {
    XdAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.lib_share_report)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RunReports.preview(report).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                Text(stringResource(R.string.report_note), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = onShare) { Text(stringResource(R.string.common_share)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
