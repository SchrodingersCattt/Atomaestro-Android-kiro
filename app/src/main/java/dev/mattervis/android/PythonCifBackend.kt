package dev.mattervis.android

import android.content.Context
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Chaquopy-backed [CifBackend]. Python is started lazily on a background thread. */
class PythonCifBackend(context: Context) : CifBackend {
    private val appContext = context.applicationContext

    private val bridge: PyObject by lazy {
        if (!Python.isStarted()) Python.start(AndroidPlatform(appContext))
        Python.getInstance().getModule("bridge")
    }

    override suspend fun analyze(path: String): String = call("analyze", path)

    override suspend fun commitMajorWithCif(path: String): String = call("commit_major_with_cif", path)

    override suspend fun generateCandidates(path: String, sourceName: String?, request: CandidateRequest): String =
        withContext(Dispatchers.IO) {
            // One synchronous Python call: it runs the MolCrysKit solver to completion and cannot be interrupted.
            bridge.callAttr(
                "generate_candidates", path, sourceName, request.method.wire, request.count, request.seed,
                request.coupled, request.independentAssemblies,
                CandidateLimits.MAX_CANDIDATES, CandidateLimits.MAX_SOURCE_BYTES, CandidateLimits.MAX_PAYLOAD_BYTES,
            ).use { it.toString() }
        }

    private suspend fun call(function: String, path: String): String = withContext(Dispatchers.IO) {
        // Release the returned Python str reference now (PyObject is AutoCloseable) instead of waiting for
        // the JVM finalizer; the long-lived `bridge` module reference is deliberately kept.
        bridge.callAttr(function, path).use { it.toString() }
    }
}
