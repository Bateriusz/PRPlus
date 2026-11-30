package pl.prplus.archive.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import pl.prplus.archive.R

@Composable
internal fun ArchiveStartupScreen(startup: StartupCatalogue, skip: () -> Unit) {
    BackHandler(onBack = skip)
    Surface(Modifier.fillMaxSize().testTag("archive-startup"), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        ) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge)
            Text(stringResource(R.string.archive_startup_heading), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge)
            LinearProgressIndicator(Modifier.fillMaxWidth())
            val observed = startup.latest
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                Text(stringResource(R.string.archive_startup_stations, observed?.refreshedStations ?: 0))
                Text(stringResource(R.string.archive_startup_programmes, observed?.refreshedProgrammes ?: 0))
                startup.retained?.takeUnless { it.isEmpty }?.let {
                    Text(stringResource(R.string.archive_startup_retained, it.stations, it.programmes, it.episodes))
                }
                if ((observed?.supplementalPending ?: 0) > 0)
                    Text(stringResource(R.string.archive_startup_supplemental, observed!!.supplementalPending))
            }
            TextButton(skip, Modifier.heightIn(min = 48.dp).testTag("skip-catalogue-startup")) {
                Text(stringResource(R.string.archive_startup_skip))
            }
        }
    }
}
