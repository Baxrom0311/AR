package com.huji.couchmirage.catalog

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import androidx.constraintlayout.widget.ConstraintLayout
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.huji.couchmirage.OpenCameraActivity
import com.huji.couchmirage.R
import com.huji.couchmirage.utils.ModelCacheHelper
import com.huji.couchmirage.utils.ModelDownloadHelper
import io.github.sceneview.SceneView
import io.github.sceneview.math.Position
import io.github.sceneview.math.Rotation
import io.github.sceneview.node.ModelNode
import java.io.File

import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class ItemDetailsActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ITEM_ID = "ITEM_ID"
        const val EXTRA_ITEM = "ITEM_DATA"
        const val EXTRA_MODEL_FILENAME = "model_filename"
    }

    private val TAG = "ItemDetailsActivity"
    @Inject
    lateinit var repository: FirebaseRepository
    private var selectedItem: CelestialBody? = null
    
    private lateinit var loadingLayout: ConstraintLayout
    private lateinit var arButton: FloatingActionButton
    private lateinit var view3DButton: FloatingActionButton
    private lateinit var arLabel: TextView
    private lateinit var gotoStoreButton: Button
    
    // 3D Preview
    private lateinit var sceneView: SceneView
    private lateinit var modelLoading: ProgressBar
    private var modelNode: ModelNode? = null
    private val rotationHandler = Handler(Looper.getMainLooper())
    private var rotationAngle = 0f
    private var isRotationRunning = false
    
    private val rotationRunnable = object : Runnable {
        override fun run() {
            modelNode?.let { node ->
                rotationAngle += 1f
                if (rotationAngle >= 360f) rotationAngle = 0f
                // Rotate around Y axis
                node.rotation = Rotation(0f, rotationAngle, 0f)
            }
            rotationHandler.postDelayed(this, 16) // ~60fps
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.item_details_activity)
        
        loadingLayout = findViewById(R.id.load_animation) 
        arButton = findViewById(R.id.ar_camera_button)
        view3DButton = findViewById(R.id.view_3d_button)
        arLabel = findViewById(R.id.ar_label) 
        gotoStoreButton = findViewById(R.id.goto_store_button)
        
        findViewById<View>(R.id.back_button).setOnClickListener {
            finish()
        }
        
        // 3D Preview setup
        sceneView = findViewById(R.id.model_scene_view)
        modelLoading = findViewById(R.id.model_loading)
        
        val preloadedItem = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_ITEM, CelestialBody::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_ITEM)
        }

        if (preloadedItem != null) {
            selectedItem = preloadedItem
            updateUI(preloadedItem)
            Log.d(
                TAG,
                "Preloaded item id=${preloadedItem.id}, name=${preloadedItem.name}, modelUrl=${preloadedItem.modelUrl}"
            )
            val preloadedUrl = preloadedItem.modelUrl
            if (!preloadedUrl.isNullOrEmpty()) {
                load3DPreview(preloadedUrl)
            } else if (preloadedItem.id.isNotBlank()) {
                Log.w(TAG, "Preloaded item has empty modelUrl, reloading by id=${preloadedItem.id}")
                loadItemDetails(preloadedItem.id)
            } else {
                onModelUnavailable("Preloaded item has no modelUrl and no item id")
            }
        } else {
            val itemId = intent.getStringExtra(EXTRA_ITEM_ID)
            if (itemId != null) {
                loadItemDetails(itemId)
            } else {
                showError(getString(R.string.item_id_not_found))
                finish()
            }
        }
        
        setupButtons()
    }
    
    private fun loadItemDetails(itemId: String) {
        repository.getCelestialBodyById(
            itemId,
            onSuccess = { item ->
                selectedItem = item
                updateUI(item)
                Log.d(TAG, "Loaded item id=${item.id}, name=${item.name}, modelUrl=${item.modelUrl}")
                // Load 3D model for preview
                val itemUrl = item.modelUrl
                if (!itemUrl.isNullOrEmpty()) {
                    load3DPreview(itemUrl)
                } else {
                    onModelUnavailable("Firestore item has empty modelUrl (id=${item.id})")
                }
            },
            onError = { e ->
                showError(getString(R.string.error_loading_details, e.message ?: ""))
            }
        )
    }

    private fun onModelUnavailable(reason: String) {
        Log.w(TAG, reason)
        modelLoading.visibility = View.GONE
    }
    
    private fun load3DPreview(modelUrl: String, fromRetry: Boolean = false) {
        modelLoading.visibility = View.VISIBLE
        Log.d(TAG, "load3DPreview start (retry=$fromRetry), url=$modelUrl")
        
        val cacheSubDir = File(cacheDir, "models").apply { mkdirs() }
        val localFile = File(cacheSubDir, ModelCacheHelper.buildCacheFileName(modelUrl))

        // Check cache
        if (localFile.exists() && localFile.length() > 0) {
            Log.d(TAG, "Using cached model for preview: ${localFile.absolutePath}")
            if (loadModelIntoScene(localFile)) return
            runCatching { localFile.delete() }
            if (fromRetry) {
                modelLoading.visibility = View.GONE
                return
            }
        }

        ModelDownloadHelper.downloadToFile(
            modelUrl = modelUrl,
            targetFile = localFile,
            onSuccess = {
                Log.d(TAG, "Preview download success: ${localFile.absolutePath}")
                val loaded = loadModelIntoScene(localFile)
                if (!loaded) {
                    runCatching { localFile.delete() }
                    if (!fromRetry) {
                        load3DPreview(modelUrl, fromRetry = true)
                    }
                }
            },
            onFailure = { e ->
                modelLoading.visibility = View.GONE
                Log.e(TAG, "Download error for preview", e)
                Toast.makeText(
                    this,
                    getString(R.string.preview_load_failed, ModelDownloadHelper.toUserMessage(e)),
                    Toast.LENGTH_SHORT
                ).show()
                if (localFile.exists()) localFile.delete()
            }
        )
    }
    
    private fun loadModelIntoScene(file: File): Boolean {
        return try {
            modelNode?.let {
                sceneView.removeChildNode(it)
            }
            modelNode = null

            val node = ModelNode(
                modelInstance = sceneView.modelLoader.createModelInstance(file = file),
                scaleToUnits = 0.8f // Fit to 0.8 meters
            ).apply {
                position = Position(0f, -0.4f, -1.0f) // Push back and center
                rotation = Rotation(0f, 0f, 0f)
            }
            modelNode = node
            sceneView.addChildNode(node)
            modelLoading.visibility = View.GONE
            startPreviewRotation()
            true
        } catch (e: Exception) {
            modelLoading.visibility = View.GONE
            Log.e(TAG, "Unable to load model for preview", e)
            false
        }
    }
    
    private fun updateUI(item: CelestialBody) {
        findViewById<TextView>(R.id.item_name_text).text = item.name
        findViewById<TextView>(R.id.item_description_text).text = item.description
        
        val factsText = buildString {
            append("Radius: ${item.radius} km\n")
            append("Mass: ${item.mass ?: "N/A"}\n")
            append("Temperature: ${item.temperature ?: "N/A"}\n")
            if (item.moons > 0) append("Moons: ${item.moons}\n")
            if (item.facts.isNotEmpty()) {
                append("\n")
                item.facts.forEach { fact ->
                    append("• $fact\n")
                }
            }
        }
        findViewById<TextView>(R.id.item_facts_text).text = factsText
        
        gotoStoreButton.text = getString(R.string.more_info_wiki)
        gotoStoreButton.setOnClickListener {
             // Encode item name so spaces, diacritics and non-ASCII letters produce a valid URL.
             val encodedName = android.net.Uri.encode(item.name)
             val url = "https://en.wikipedia.org/wiki/$encodedName"
             val browserIntent = Intent(Intent.ACTION_VIEW, url.toUri()).apply {
                 addCategory(Intent.CATEGORY_BROWSABLE)
             }
             if (browserIntent.resolveActivity(packageManager) != null) {
                 startActivity(browserIntent)
             } else {
                 Toast.makeText(this, R.string.browser_not_available, Toast.LENGTH_SHORT).show()
             }
        }
        
        setupGenericButtons()
    }
    
    private fun setupButtons() {
        arButton.setOnClickListener {
            selectedItem?.let { item ->
                val url = item.modelUrl
                if (!url.isNullOrEmpty()) {
                    downloadAndOpen(url, isAR = true)
                } else {
                    Toast.makeText(this, R.string.no_3d_model, Toast.LENGTH_SHORT).show()
                }
            }
        }
        
        view3DButton.setOnClickListener {
            selectedItem?.let { item ->
                val url = item.modelUrl
                if (!url.isNullOrEmpty()) {
                    downloadAndOpen(url, isAR = false)
                } else {
                    Toast.makeText(this, R.string.no_3d_model, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    
    private fun setupGenericButtons() {
        val favButton = findViewById<FloatingActionButton>(R.id.favorite_button)
        
        // Check initial state
        selectedItem?.let { item ->
            val isFav = com.huji.couchmirage.utils.FavoritesManager.isFavorite(this, item.id)
            updateFavoriteIcon(favButton, isFav)
            
            favButton.setOnClickListener {
                val newState = com.huji.couchmirage.utils.FavoritesManager.toggleFavorite(this, item.id)
                updateFavoriteIcon(favButton, newState)
                
                val msg = if (newState) getString(R.string.favorite_added) else getString(R.string.favorite_removed)
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }
    
    private fun updateFavoriteIcon(button: FloatingActionButton, isFavorite: Boolean) {
        if (isFavorite) {
            button.setImageResource(R.drawable.ic_favorite_filled)
            button.setColorFilter("#FF4081".toColorInt()) // Pink tint
        } else {
            button.setImageResource(R.drawable.ic_favorite_border)
            button.setColorFilter(android.graphics.Color.WHITE) // White tint
        }
    }
    
    private fun downloadAndOpen(url: String, isAR: Boolean) {
        if (::loadingLayout.isInitialized) loadingLayout.visibility = View.VISIBLE
        Log.d(TAG, "downloadAndOpen start isAR=$isAR url=$url")
        
        val cacheSubDir = File(cacheDir, "models").apply { mkdirs() }
        val localFile = File(cacheSubDir, ModelCacheHelper.buildCacheFileName(url))

        // Check cache
        if (localFile.exists() && localFile.length() > 0) {
            Log.d(TAG, "Using cached model: ${localFile.absolutePath}")
            if (::loadingLayout.isInitialized) loadingLayout.visibility = View.GONE
            if (isAR) openAR(localFile) else open3D(localFile)
            return
        }

        ModelDownloadHelper.downloadToFile(
            modelUrl = url,
            targetFile = localFile,
            onSuccess = {
                Log.d(TAG, "Download success: ${localFile.absolutePath}")
                if (::loadingLayout.isInitialized) loadingLayout.visibility = View.GONE
                if (isAR) openAR(localFile) else open3D(localFile)
            },
            onFailure = { e ->
                if (::loadingLayout.isInitialized) loadingLayout.visibility = View.GONE
                Toast.makeText(
                    this,
                    ModelDownloadHelper.toUserMessage(e),
                    Toast.LENGTH_SHORT
                ).show()
                Log.e(TAG, "Download error", e)
                if (localFile.exists()) localFile.delete()
            }
        )
    }
    
    private fun openAR(file: File) {
        val intent = Intent(this, OpenCameraActivity::class.java).apply {
            putExtra(EXTRA_MODEL_FILENAME, file.absolutePath)
             putExtra("model_length", 0.5f)
             putExtra("model_width", 0.5f)
             putExtra("model_height", 0.5f)
             putExtra("auto_place", true)
        }
        startActivity(intent)
    }
    
    private fun open3D(file: File) {
        val intent = Intent(this, ModelViewActivity::class.java).apply {
            putExtra(EXTRA_MODEL_FILENAME, file.absolutePath)
        }
        startActivity(intent)
    }

    private fun showError(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun startPreviewRotation() {
        if (isRotationRunning || modelNode == null) return
        isRotationRunning = true
        rotationHandler.post(rotationRunnable)
    }

    private fun stopPreviewRotation() {
        isRotationRunning = false
        rotationHandler.removeCallbacks(rotationRunnable)
    }
    
    override fun onResume() {
        super.onResume()
        if (::sceneView.isInitialized) {
            // sceneView.resume()
            startPreviewRotation()
        }
    }
    
    override fun onPause() {
        super.onPause()
        stopPreviewRotation()
        if (::sceneView.isInitialized) {
            // sceneView.pause()
        }
    }
    
    override fun onDestroy() {
        super.onDestroy()
        stopPreviewRotation()
        if (::sceneView.isInitialized) {
            try {
                sceneView.destroy()
            } catch (e: Exception) {
                Log.e(TAG, "Error in onDestroy", e)
            }
        }
    }
}
