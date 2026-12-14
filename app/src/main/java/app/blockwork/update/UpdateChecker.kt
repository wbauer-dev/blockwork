package app.blockwork.update

import app.blockwork.BuildConfig
import app.blockwork.data.update.ReleaseCheck
import app.blockwork.data.update.ReleaseClient
import app.blockwork.data.update.UpdateCheckStore
import app.blockwork.di.ApplicationScope
import app.blockwork.domain.update.AppVersion
import app.blockwork.training.TrainingController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** A newer release than the installed one; [dismissed] = the user tapped "Later" on its notice. */
data class AvailableUpdate(val version: String, val url: String, val dismissed: Boolean)

sealed interface CheckOutcome {
    data class UpdateAvailable(val version: String) : CheckOutcome
    data object UpToDate : CheckOutcome
    data class Failed(val message: String) : CheckOutcome
}

/**
 * Opt-in check for a newer release on GitHub (Settings → App updates). It only tells the user; the
 * APK is downloaded and installed by hand from the release page. Never checks during a workout.
 */
@Singleton
class UpdateChecker @Inject constructor(
    private val store: UpdateCheckStore,
    private val client: ReleaseClient,
    private val training: TrainingController,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val mutex = Mutex()
    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    /** Monotonic time of the last automatic attempt in this process, so being offline does not mean a request per app start. */
    private var lastAutoAttempt: Long? = null

    val state = store.state

    /** null while the check is off, or when the installed version is the latest. */
    val available: Flow<AvailableUpdate?> = store.state.map { s ->
        val tag = s.latestTag
        val url = s.latestUrl
        if (!s.enabled || tag == null || url == null || !AppVersion.isUpdate(BuildConfig.VERSION_NAME, tag)) null
        else AvailableUpdate(AppVersion.parse(tag).toString(), url, dismissed = s.dismissedTag == tag)
    }.distinctUntilChanged()

    /** On app start: checks if enabled and the last check is a day old. Development builds only check on request. */
    fun checkIfDue() {
        if (BuildConfig.DEBUG) return
        scope.launch {
            val s = store.state.first()
            if (!s.enabled || training.isActive) return@launch
            val now = System.currentTimeMillis()
            val last = s.lastCheckedAt
            if (last != null && now - last in 0 until CHECK_INTERVAL_MS) return@launch
            val mono = System.nanoTime() / 1_000_000
            lastAutoAttempt?.let { if (mono - it < RETRY_AFTER_FAILURE_MS) return@launch }
            lastAutoAttempt = mono
            check()
        }
    }

    /** "Check now" in Settings, and right after the user switched the check on. */
    suspend fun check(): CheckOutcome = mutex.withLock {
        _checking.value = true
        try {
            val result = withContext(Dispatchers.IO) { client.latest() }
            val now = System.currentTimeMillis()
            when (result) {
                is ReleaseCheck.Found -> {
                    store.recordResult(now, result.tag, result.url)
                    if (AppVersion.isUpdate(BuildConfig.VERSION_NAME, result.tag)) {
                        CheckOutcome.UpdateAvailable(AppVersion.parse(result.tag).toString())
                    } else {
                        CheckOutcome.UpToDate
                    }
                }
                ReleaseCheck.NoRelease -> {
                    store.recordResult(now, null, null)
                    CheckOutcome.UpToDate
                }
                is ReleaseCheck.Failed -> {
                    store.recordError(result.message)
                    CheckOutcome.Failed(result.message)
                }
            }
        } finally {
            _checking.value = false
        }
    }

    suspend fun setEnabled(enabled: Boolean) = store.setEnabled(enabled)

    /** Hides the home-screen notice for the latest known release; the next release shows it again. */
    suspend fun dismiss() {
        store.state.first().latestTag?.let { store.dismiss(it) }
    }

    companion object {
        const val CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L
        const val RETRY_AFTER_FAILURE_MS = 60 * 60 * 1000L
    }
}
