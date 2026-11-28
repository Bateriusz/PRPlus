package pl.prplus.archive.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import pl.prplus.archive.R

internal object ArchiveLandingContent {
    @StringRes val title = R.string.archive_title
    @StringRes val status = R.string.archive_unconfigured_title
    @StringRes val details = R.string.archive_unconfigured_detail
    @StringRes val attribution = R.string.unofficial_notice
}

@Composable
internal fun ArchiveLandingScreen() {
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { windowPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(windowPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text(
                text = stringResource(ArchiveLandingContent.title),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineMedium,
            )
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(ArchiveLandingContent.status),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = stringResource(ArchiveLandingContent.details),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
            Text(
                text = stringResource(ArchiveLandingContent.attribution),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
