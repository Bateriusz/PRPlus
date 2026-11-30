package pl.prplus.archive

import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner
import pl.prplus.archive.playback.LocalCatalogueTesting

/** Default application instrumentation is never allowed to contact the public catalogue. */
class OfflineAndroidTestRunner : AndroidJUnitRunner() {
    override fun onCreate(arguments: Bundle?) {
        LocalCatalogueTesting.offlineInstrumentation = true
        super.onCreate(arguments)
    }
}
