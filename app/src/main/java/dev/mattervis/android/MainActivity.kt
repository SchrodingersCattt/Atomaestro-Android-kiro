package dev.mattervis.android

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.chaquo.python.PyException
import com.chaquo.python.Python
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

class MainActivity : AppCompatActivity() {
    
    private lateinit var atomView: AtomView
    private lateinit var errorTextView: TextView
    private lateinit var openCifButton: Button
    private lateinit var showGroup1Button: Button
    private lateinit var showAllButton: Button
    private lateinit var commitMajorButton: Button
    
    private var currentCifPath: String? = null
    private var currentGroups: List<String> = emptyList()
    
    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                loadCifFromUri(uri)
            }
        }
    }
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        
        // Initialize views
        atomView = findViewById(R.id.atomView)
        errorTextView = findViewById(R.id.errorTextView)
        openCifButton = findViewById(R.id.openCifButton)
        showGroup1Button = findViewById(R.id.showGroup1Button)
        showAllButton = findViewById(R.id.showAllButton)
        commitMajorButton = findViewById(R.id.commitMajorButton)
        
        // Setup button click listeners
        openCifButton.setOnClickListener {
            openCifFile()
        }
        
        showGroup1Button.setOnClickListener {
            showGroup("1")
        }
        
        showAllButton.setOnClickListener {
            showAllGroups()
        }
        
        commitMajorButton.setOnClickListener {
            commitMajorComponent()
        }
        
        // Initially disable group/commit buttons until CIF is loaded
        updateButtonStates(false)
    }
    
    private fun openCifFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "text/plain",
                "application/x-gzip",
                "application/octet-stream"
            ))
        }
        openDocumentLauncher.launch(intent)
    }
    
    private fun loadCifFromUri(uri: Uri) {
        errorTextView.text = "Loading CIF file..."
        
        // Read CIF content from URI
        val cifContent = try {
            contentResolver.openInputStream(uri)?.use { inputStream ->
                BufferedReader(InputStreamReader(inputStream)).readText()
            }
        } catch (e: Exception) {
            errorTextView.text = "Error reading file: ${e.message}"
            return
        }
        
        if (cifContent.isNullOrEmpty()) {
            errorTextView.text = "File is empty or could not be read"
            return
        }
        
        // Save to temporary file
        val tempFile = File(cacheDir, "temp.cif")
        tempFile.writeText(cifContent)
        currentCifPath = tempFile.absolutePath
        
        // Analyze CIF using Python bridge
        analyzeCif(tempFile.absolutePath)
    }
    
    private fun analyzeCif(cifPath: String) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val python = Python.getInstance()
                val bridge = python.getModule("bridge")
                val resultJson = bridge.callAttr("analyze", cifPath).toString()
                
                withContext(Dispatchers.Main) {
                    handleAnalysisResult(resultJson)
                }
            } catch (e: PyException) {
                withContext(Dispatchers.Main) {
                    errorTextView.text = "Python error: ${e.message}"
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    errorTextView.text = "Error analyzing CIF: ${e.message}"
                }
            }
        }
    }
    
    private fun handleAnalysisResult(resultJson: String) {
        try {
            val json = JSONObject(resultJson)
            if (json.has("error")) {
                errorTextView.text = "Analysis error: ${json.getString("error")}"
                return
            }
            val atoms = atomsFromSnapshot(json)
            atomView.setStructure(atoms.first, atoms.second)
            atomView.showGroup(null)
            currentGroups = atoms.first.map { it.group }.distinct()
            errorTextView.text = "CIF loaded. ${atoms.first.size} sites, revision ${json.optInt("revision", 1)}."
            updateButtonStates(true)
            showGroup1Button.isEnabled = "1" in currentGroups
        } catch (e: Exception) {
            errorTextView.text = "Error parsing analysis result: ${e.message}"
        }
    }

    private fun atomsFromSnapshot(json: JSONObject): Pair<List<AtomView.Atom>, List<AtomView.Bond>> {
        val sites = json.getJSONArray("sites")
        val raw = mutableListOf<AtomView.Atom>()
        var sx = 0.0
        var sy = 0.0
        var sz = 0.0
        for (i in 0 until sites.length()) {
            val site = sites.getJSONObject(i)
            val position = site.getJSONArray("position")
            val x = position.getDouble(0)
            val y = position.getDouble(1)
            val z = position.getDouble(2)
            sx += x
            sy += y
            sz += z
            raw.add(
                AtomView.Atom(
                    x = x.toFloat(),
                    y = y.toFloat(),
                    z = z.toFloat(),
                    radius = 18f,
                    color = ContextCompat.getColor(this, R.color.atom_default),
                    occupancy = site.getDouble("occupancy").toFloat(),
                    group = site.getString("disorder_group")
                )
            )
        }
        val count = raw.size.coerceAtLeast(1)
        val cx = (sx / count).toFloat()
        val cy = (sy / count).toFloat()
        val cz = (sz / count).toFloat()
        val atoms = raw.map { atom ->
            atom.copy(x = atom.x - cx, y = atom.y - cy, z = atom.z - cz)
        }
        val bonds = mutableListOf<AtomView.Bond>()
        if (json.has("bonds")) {
            val bondArray = json.getJSONArray("bonds")
            for (i in 0 until bondArray.length()) {
                val bond = bondArray.getJSONObject(i)
                val left = bond.getInt("left")
                val right = bond.getInt("right")
                if (left in atoms.indices && right in atoms.indices) {
                    bonds.add(AtomView.Bond(atoms[left], atoms[right]))
                }
            }
        }
        return atoms to bonds
    }
    
    private fun showGroup(group: String) {
        atomView.showGroup(group)
        errorTextView.text = "Showing disorder group $group"
    }
    
    private fun showAllGroups() {
        atomView.showGroup(null)
        errorTextView.text = "Showing all atoms"
    }
    
    private fun commitMajorComponent() {
        currentCifPath?.let { cifPath ->
            errorTextView.text = "Committing major disorder component..."
            
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val python = Python.getInstance()
                    val bridge = python.getModule("bridge")
                    val resultJson = bridge.callAttr("commit_major", cifPath).toString()
                    
                    withContext(Dispatchers.Main) {
                        handleCommitResult(resultJson)
                    }
                } catch (e: PyException) {
                    withContext(Dispatchers.Main) {
                        errorTextView.text = "Python error during commit: ${e.message}"
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        errorTextView.text = "Error committing major component: ${e.message}"
                    }
                }
            }
        } ?: run {
            errorTextView.text = "No CIF file loaded"
        }
    }
    
    private fun handleCommitResult(resultJson: String) {
        try {
            val json = JSONObject(resultJson)
            
            if (json.has("error")) {
                errorTextView.text = "Commit error: ${json.getString("error")}"
                return
            }
            
            errorTextView.text = "Committed major component as revision ${json.optInt("revision", 2)}."
            val rendered = atomsFromSnapshot(json)
            atomView.setStructure(rendered.first, rendered.second)
            atomView.showGroup(null)
            
        } catch (e: Exception) {
            errorTextView.text = "Error parsing commit result: ${e.message}"
        }
    }
    
    private fun updateButtonStates(cifLoaded: Boolean) {
        showGroup1Button.isEnabled = cifLoaded
        showAllButton.isEnabled = cifLoaded
        commitMajorButton.isEnabled = cifLoaded
    }
    
    companion object {
        private const val TAG = "MainActivity"
    }
}