package dev.mattervis.android

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import java.io.File

/** Keeps the session (and any running load/commit) alive across configuration changes. */
class SessionViewModel(app: Application) : AndroidViewModel(app) {
    val controller = SessionController(
        scope = viewModelScope,
        io = Dispatchers.IO,
        tempDir = File(app.cacheDir, "cif"),
        backend = PythonCifBackend(app),
        // Private, not backed up, not in the Binder saved-state bundle: lets a killed process rebuild the session.
        store = SessionStore(File(app.noBackupFilesDir, "session")),
    )

    /** Camera carried across one configuration change. In memory only: not persisted, not in the Binder bundle. */
    internal var pendingCamera: CameraSnapshot? = null

    override fun onCleared() {
        controller.release()
    }
}
