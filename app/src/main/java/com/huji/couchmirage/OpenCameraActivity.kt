package com.huji.couchmirage

import android.annotation.SuppressLint
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.graphics.createBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Plane
import com.google.ar.core.Point
import com.google.ar.core.Pose
import com.huji.couchmirage.catalog.ItemDetailsActivity
import com.huji.couchmirage.utils.ARScaleHelper
import io.github.sceneview.ar.ARSceneView
import io.github.sceneview.ar.node.AnchorNode 
import io.github.sceneview.math.Position
import io.github.sceneview.math.Rotation
import io.github.sceneview.math.Scale
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import io.github.sceneview.node.ModelNode
import io.github.sceneview.node.Node
import java.util.concurrent.atomic.AtomicBoolean
import com.google.android.filament.EntityManager
import com.google.android.filament.LightManager

import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class OpenCameraActivity : AppCompatActivity() {
    
    private val TAG = "OpenCameraActivity"
    private val CAMERA_PERMISSION_REQUEST_CODE = 1001
    private val STORAGE_PERMISSION_REQUEST_CODE = 1003
    private val PIXEL_COPY_TIMEOUT_MS = 5_000L

    private lateinit var sceneView: ARSceneView
    var file: File? = null
    private var isModelLoaded = false
    
    // Parameters
    private val TARGET_MODEL_DIAMETER_M = 0.8f
    private val MAX_ADAPTIVE_TARGET_DIAMETER_M = 1.1f
    private val MIN_NODE_SCALE = 0.0005f
    private val MAX_NODE_SCALE = 0.8f
    private val FALLBACK_NODE_SCALE = 0.03f
    private val INVALID_EXTENT_THRESHOLD = 0.02f
    private val AIR_PLACEMENT_FORWARD_M = 1.5f
    private val CAMERA_MODEL_SAFETY_MARGIN_M = 0.25f
    private val MIN_ALLOWED_MODEL_RADIUS_M = 0.08f
    private val INSIDE_WARNING_BUFFER_M = 0.05f
    private val INSIDE_WARNING_COOLDOWN_MS = 4500L

    private var placedModelNode: ModelNode? = null
    private var anchorNode: AnchorNode? = null
    
    private var placedModelRadiusM = 0f
    private var lastInsideWarningMs = 0L
    private var autoPlaceRequested = false
    private var autoPlaceDone = false
    private var isRepositionMode = false
    private var placementRequestId = 0
    private val studioLightNodes = mutableListOf<Node>()
    private val studioLightEntities = mutableListOf<Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.open_camera)

        setupClearButton() 
        setupPlaceButton()
        setupScreenshotButton()
        checkIntentForModel()

        if (!isArSupportedOnDevice()) {
            Toast.makeText(this, R.string.ar_not_supported, Toast.LENGTH_LONG).show()
            finish()
            return
        }

        if (checkCameraPermission()) {
            initializeAR()
        } else {
            requestCameraPermission()
        }
    }
    
    private fun checkCameraPermission(): Boolean {
        return ActivityCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }

    private fun isArSupportedOnDevice(): Boolean {
        return when (ArCoreApk.getInstance().checkAvailability(this)) {
            ArCoreApk.Availability.UNSUPPORTED_DEVICE_NOT_CAPABLE -> false
            else -> true
        }
    }
    
    private fun requestCameraPermission() {
        ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.CAMERA),
            CAMERA_PERMISSION_REQUEST_CODE
        )
    }
    
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            CAMERA_PERMISSION_REQUEST_CODE -> {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    initializeAR()
                } else {
                    Toast.makeText(this, R.string.camera_permission_required, Toast.LENGTH_LONG).show()
                    finish()
                }
            }
            STORAGE_PERMISSION_REQUEST_CODE -> {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    takeScreenshot()
                } else {
                    Toast.makeText(this, R.string.storage_permission_required, Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    
    @SuppressLint("ClickableViewAccessibility")
    private fun initializeAR() {
        try {
            sceneView = findViewById(R.id.fragment)
            
            sceneView.configureSession { session, config ->
                 config.lightEstimationMode = Config.LightEstimationMode.ENVIRONMENTAL_HDR
                 config.depthMode = if (session.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) {
                     Config.DepthMode.AUTOMATIC
                 } else {
                     Config.DepthMode.DISABLED
                 }
                 config.focusMode = Config.FocusMode.AUTO
                 config.planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
            }

            // Fix for metallic models being black (Earth issue)
            setupStudioLighting()
            
            sceneView.setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_UP && event.pointerCount == 1) {
                    val canReplaceByTap = placedModelNode == null || isRepositionMode
                    if (!canReplaceByTap) return@setOnTouchListener false

                    val frame = sceneView.frame ?: return@setOnTouchListener false
                    val hitResult = frame.hitTest(event).firstOrNull { hit ->
                        val trackable = hit.trackable
                        (trackable is Plane && trackable.isPoseInPolygon(hit.hitPose)) ||
                            (trackable is Point && trackable.orientationMode == Point.OrientationMode.ESTIMATED_SURFACE_NORMAL)
                    } ?: return@setOnTouchListener false

                    val anchor = hitResult.createAnchor()
                    placeModel(anchor, isAir = false)
                    isRepositionMode = false
                    sceneView.performClick()
                    return@setOnTouchListener true
                }
                return@setOnTouchListener false
            }

            // Instructions logic
            val instructionView = findViewById<View>(R.id.instruction_container)
            instructionView?.visibility = View.VISIBLE
            
            // Instructions visibility loop
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    while (isActive) {
                        delay(500)

                        if (placedModelNode != null) {
                            if (instructionView?.visibility == View.VISIBLE) {
                                instructionView.visibility = View.GONE
                            }
                            monitorInsideModel()
                            continue
                        }

                        tryAutoPlaceModel()

                        // Check if any plane is TRACKING
                        val allPlanes = sceneView.session?.getAllTrackables(Plane::class.java)
                        val isTracking = allPlanes?.any {
                            it.trackingState == com.google.ar.core.TrackingState.TRACKING
                        } == true

                        if (isTracking) {
                            if (instructionView?.visibility == View.VISIBLE) {
                                instructionView.visibility = View.GONE
                            }
                        } else {
                            if (instructionView?.visibility != View.VISIBLE) {
                                instructionView?.visibility = View.VISIBLE
                            }
                        }
                    }
                }
            }
            
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize AR SceneView", e)
            Toast.makeText(
                this,
                getString(R.string.ar_init_failed, e.message ?: ""),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun setupStudioLighting() {
        try {
            clearStudioLighting()

            // 1. Key Light (Main Sun) - Bright, from top-right-front
            val keyLightEntity = EntityManager.get().create()
            studioLightEntities.add(keyLightEntity)
            LightManager.Builder(LightManager.Type.DIRECTIONAL)
                .color(1.0f, 1.0f, 1.0f)
                .intensity(110000.0f) // Very bright
                .direction(-1.0f, -1.0f, -1.0f) // Down and forward-right
                .castShadows(true)
                .build(sceneView.engine, keyLightEntity)
            
            val keyLightNode = Node(sceneView.engine, keyLightEntity)
            sceneView.addChildNode(keyLightNode)
            studioLightNodes.add(keyLightNode)

            // 2. Fill Light (Softener) - Softer, from left
            val fillLightEntity = EntityManager.get().create()
            studioLightEntities.add(fillLightEntity)
            LightManager.Builder(LightManager.Type.DIRECTIONAL)
                .color(0.9f, 0.9f, 1.0f) // Slightly cool
                .intensity(50000.0f) 
                .direction(1.0f, -0.5f, -0.5f) // From left-side
                .castShadows(false)
                .build(sceneView.engine, fillLightEntity)
            val fillLightNode = Node(sceneView.engine, fillLightEntity)
            sceneView.addChildNode(fillLightNode)
            studioLightNodes.add(fillLightNode)

            // 3. Back Light (Rim) - Separates model from background
            val backLightEntity = EntityManager.get().create()
            studioLightEntities.add(backLightEntity)
            LightManager.Builder(LightManager.Type.DIRECTIONAL)
                .color(1.0f, 0.9f, 0.8f) // Slightly warm
                .intensity(60000.0f)
                .direction(0.0f, -1.0f, 1.0f) // From behind/top
                .castShadows(false)
                .build(sceneView.engine, backLightEntity)
            val backLightNode = Node(sceneView.engine, backLightEntity)
            sceneView.addChildNode(backLightNode)
            studioLightNodes.add(backLightNode)
            
            Log.d(TAG, "Studio lighting setup complete")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to setup studio lighting", e)
        }
    }

    private fun clearStudioLighting() {
        if (::sceneView.isInitialized) {
            studioLightNodes.toList().forEach { lightNode ->
                try {
                    sceneView.removeChildNode(lightNode)
                    lightNode.destroy()
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to clear light node", e)
                }
            }
        }
        studioLightNodes.clear()

        studioLightEntities.toList().forEach { entity ->
            try {
                EntityManager.get().destroy(entity)
            } catch (_: Exception) {
            }
        }
        studioLightEntities.clear()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::sceneView.isInitialized) {
            onClear()
            clearStudioLighting()
            try {
                sceneView.destroy()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to destroy AR scene", e)
            }
        }
        placedModelNode = null
        anchorNode = null
    }

    private fun checkIntentForModel() {
        val resolvedFile = resolveModelFileFromIntent()
        if (resolvedFile != null) {
            file = resolvedFile
            isModelLoaded = true
            Toast.makeText(this, R.string.model_valid, Toast.LENGTH_SHORT).show()
            
            if (intent.getBooleanExtra("auto_place", false)) {
                autoPlaceRequested = true
                autoPlaceDone = false
                attemptAutoPlaceIfReady()
            }
        }
    }

    private fun attemptAutoPlaceIfReady() {
        if (!::sceneView.isInitialized) return
        tryAutoPlaceModel()
    }

    private fun resolveModelFileFromIntent(): File? {
        val modelFilename = intent.getStringExtra(ItemDetailsActivity.EXTRA_MODEL_FILENAME)
        
        if (modelFilename.isNullOrBlank()) {
             Log.w(TAG, "No model filename provided in intent")
             return null
        }

        // 1. Try treating it as a full absolute path
        val asFile = File(modelFilename)
        if (asFile.exists() && asFile.isFile && asFile.length() > 0) {
             return asFile
        }

        // 2. Try simple filename in cache (legacy behavior)
        val simpleName = File(modelFilename).name // safer than substringAfterLast
        val cacheSubDir = File(cacheDir, "models")
        val candidate = File(cacheSubDir, simpleName)
        
        if (candidate.exists() && candidate.isFile && candidate.length() > 0) {
            return candidate
        }
        
        Log.e(TAG, "Could not resolve model file: $modelFilename")
        return null
    }

    private fun placeModelInAir() {
         if (!::sceneView.isInitialized) return
         val frame = sceneView.frame ?: return
         val session = sceneView.session ?: return

         // 1. Try to hit a plane or feature point in the center of the screen for stability
         val center = io.github.sceneview.math.Position(sceneView.width / 2f, sceneView.height / 2f)
         // Note: hitTest uses check for Planes and Feature Points.
         val hits = frame.hitTest(center.x, center.y)
         
         // Filter for Plane or Point with orientation (more stable than raw point)
         val bestHit = hits.firstOrNull { hit ->
             val trackable = hit.trackable
             trackable is Plane || (trackable is com.google.ar.core.Point && trackable.orientationMode == com.google.ar.core.Point.OrientationMode.ESTIMATED_SURFACE_NORMAL)
         }

         if (bestHit != null) {
             // We hit a stable surface! Use it.
             val anchor = bestHit.createAnchor()
             val newAnchorNode = AnchorNode(sceneView.engine, anchor)
             sceneView.addChildNode(newAnchorNode)
             
             // If we hit a plane, we can treat it as surface placement (shadows ON)
             // But the function is called "Air". Let's assume stability is key.
             // If the user hit a plane, show shadows.
             val hitIsPlane = bestHit.trackable is Plane
             placeModel(anchor, isAir = !hitIsPlane, existingAnchorNode = newAnchorNode)
             Toast.makeText(
                this,
                if (hitIsPlane) R.string.placed_on_surface_stable else R.string.placed_on_point,
                Toast.LENGTH_SHORT
            ).show()
             return
         }

         // 2. Fallback: Place in front of camera (Floating) if no surface found
         if (session.getAllTrackables(Plane::class.java).isEmpty()) {
             Toast.makeText(this, R.string.move_phone_to_detect, Toast.LENGTH_SHORT).show()
         }
         
         val camera = frame.camera
         val pose = camera.pose.compose(Pose.makeTranslation(0f, 0f, -AIR_PLACEMENT_FORWARD_M))
         val anchor = session.createAnchor(pose)
         
         val newAnchorNode = AnchorNode(sceneView.engine, anchor)
         sceneView.addChildNode(newAnchorNode)
         
         placeModel(anchor, isAir = true, existingAnchorNode = newAnchorNode)
         Toast.makeText(this, R.string.placed_in_air, Toast.LENGTH_SHORT).show()
    }

    private fun placeModel(anchor: com.google.ar.core.Anchor?, isAir: Boolean, existingAnchorNode: AnchorNode? = null) {
        val modelFile = file ?: return
        if (!isModelLoaded) return

        placementRequestId += 1
        val requestId = placementRequestId
        onClear(invalidatePlacementRequest = false)

        val currentAnchorNode = existingAnchorNode ?: if (anchor != null) {
             val node = AnchorNode(sceneView.engine, anchor)
             sceneView.addChildNode(node)
             node
        } else {
             return
        }
        anchorNode = currentAnchorNode
        
        lifecycleScope.launch {
            try {
                // Use named argument 'file' to ensure Sceneview treats it as a file, not asset
                val modelInstance = sceneView.modelLoader.createModelInstance(file = modelFile)
                if (requestId != placementRequestId || anchorNode != currentAnchorNode) return@launch
                runOnUiThread {
                    findViewById<View>(R.id.instruction_container)?.visibility = View.GONE
                }
                val modelNode = ModelNode(
                    modelInstance = modelInstance,
                    scaleToUnits = null
                )
                 modelNode.isShadowCaster = !isAir
                 modelNode.isShadowReceiver = !isAir
                 modelNode.isTouchable = true
                 modelNode.isPositionEditable = true
                 modelNode.isRotationEditable = true
                 modelNode.isScaleEditable = true
                 
                 currentAnchorNode.addChildNode(modelNode)
                 placedModelNode = modelNode
                 
                 val maxExtent = ARScaleHelper.extractModelExtent(modelNode)
                 val targetDiameter = ARScaleHelper.adaptiveTargetSize(
                    baseSize = TARGET_MODEL_DIAMETER_M,
                    maxAdaptiveSize = MAX_ADAPTIVE_TARGET_DIAMETER_M,
                    smallestScreenWidthDp = resources.configuration.smallestScreenWidthDp
                 )
                 
                 var finalScale = ARScaleHelper.computeSafeScale(
                    modelExtent = maxExtent,
                    targetDiameter = targetDiameter,
                    minScale = MIN_NODE_SCALE,
                    maxScale = MAX_NODE_SCALE,
                    fallbackScale = FALLBACK_NODE_SCALE,
                    invalidExtentThreshold = INVALID_EXTENT_THRESHOLD
                )
                
                val cameraDist = cameraDistanceToNode(currentAnchorNode)
                if (cameraDist != null) {
                     val maxScaleByDistance = ARScaleHelper.maxScaleAllowedByCameraDistance(
                        cameraDistance = cameraDist,
                        modelExtent = maxExtent,
                        cameraSafetyMargin = CAMERA_MODEL_SAFETY_MARGIN_M,
                        minAllowedRadius = MIN_ALLOWED_MODEL_RADIUS_M,
                        minScale = MIN_NODE_SCALE,
                        maxScale = MAX_NODE_SCALE,
                        invalidExtentThreshold = INVALID_EXTENT_THRESHOLD
                    )
                    finalScale = minOf(finalScale, maxScaleByDistance)
                }
                
                modelNode.scale = Scale(finalScale)
                modelNode.editableScaleRange = MIN_NODE_SCALE..MAX_NODE_SCALE
                
                placedModelRadiusM = ARScaleHelper.estimateRenderedRadius(
                    modelExtent = maxExtent,
                    scale = finalScale,
                    fallbackDiameter = targetDiameter,
                    minAllowedRadius = MIN_ALLOWED_MODEL_RADIUS_M,
                    invalidExtentThreshold = INVALID_EXTENT_THRESHOLD
                )

                findViewById<View>(R.id.clear)?.visibility = View.VISIBLE
                isRepositionMode = false
            } catch (e: Exception) {
                if (requestId != placementRequestId) return@launch
                Log.e(TAG, "Failed to load model", e)
                Toast.makeText(this@OpenCameraActivity, R.string.model_load_failed, Toast.LENGTH_SHORT).show()
                if (modelFile.absolutePath.startsWith(File(cacheDir, "models").absolutePath)) {
                    runCatching { modelFile.delete() }
                }
                onClear()
            }
        }
    }

    private fun cameraDistanceToNode(node: Node): Float? {
        val cameraPosition = sceneView.cameraNode.worldPosition
        val nodePosition = node.worldPosition
        return ARScaleHelper.distance(
            cameraPosition.x, cameraPosition.y, cameraPosition.z,
            nodePosition.x, nodePosition.y, nodePosition.z
        )
    }

    private fun monitorInsideModel() {
        val modelNode = placedModelNode ?: return
        val cameraDist = cameraDistanceToNode(modelNode) ?: return
        
        val insideThreshold = maxOf(placedModelRadiusM - INSIDE_WARNING_BUFFER_M, MIN_ALLOWED_MODEL_RADIUS_M)
        if (cameraDist >= insideThreshold) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastInsideWarningMs < INSIDE_WARNING_COOLDOWN_MS) return
        lastInsideWarningMs = now
        Toast.makeText(this, R.string.inside_model_warning, Toast.LENGTH_SHORT).show()
    }

    private fun onClear(invalidatePlacementRequest: Boolean = true) {
        if (invalidatePlacementRequest) {
            placementRequestId += 1
        }
        anchorNode?.let {
            sceneView.removeChildNode(it)
            it.destroy()
        }
        anchorNode = null
        placedModelNode = null
        placedModelRadiusM = 0f
        isRepositionMode = false
        findViewById<View>(R.id.clear)?.visibility = View.GONE
    }
    
    private fun setupPlaceButton() {
        val placeBtn = findViewById<FloatingActionButton>(R.id.fab_place)
        placeBtn.setOnClickListener {
            if (placedModelNode == null) {
                placeModelInAir()
            } else {
                isRepositionMode = true
                Toast.makeText(this, R.string.tap_new_location, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setupClearButton() {
        val clear: View = findViewById(R.id.clear)
        clear.setOnClickListener {
            onClear()
        }
        clear.visibility = View.GONE
    }
    
    private fun setupScreenshotButton() {
        val cameraBtn = findViewById<FloatingActionButton>(R.id.fab_camera)
        cameraBtn.setOnClickListener {
            takeScreenshot()
        }
    }

    /**
     * On API < 29 writing via [MediaStore.Images.Media.EXTERNAL_CONTENT_URI]
     * still requires WRITE_EXTERNAL_STORAGE. On API >= 29 scoped storage
     * handles it and no runtime permission is needed.
     */
    private fun ensureStoragePermissionOrRequest(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return true
        val granted = ActivityCompat.checkSelfPermission(
            this,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) return true
        ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
            STORAGE_PERMISSION_REQUEST_CODE
        )
        return false
    }
    
    private fun takeScreenshot() {
        if (!::sceneView.isInitialized) {
            Toast.makeText(this, R.string.screenshot_failed, Toast.LENGTH_SHORT).show()
            return
        }

        if (!ensureStoragePermissionOrRequest()) {
            // Will retry after permission result.
            return
        }

        val view = sceneView
        if (view.width <= 0 || view.height <= 0) {
            Toast.makeText(this, R.string.screenshot_failed, Toast.LENGTH_SHORT).show()
            return
        }

        var handlerThread: android.os.HandlerThread? = null

        try {
            val bitmap = createBitmap(
                view.width,
                view.height,
                android.graphics.Bitmap.Config.ARGB_8888
            )
            val pixelCopyThread = android.os.HandlerThread("PixelCopier")
            handlerThread = pixelCopyThread
            pixelCopyThread.start()
            val threadClosed = AtomicBoolean(false)
            val callbackFired = AtomicBoolean(false)
            val pixelCopyHandler = android.os.Handler(pixelCopyThread.looper)
            val mainHandler = android.os.Handler(mainLooper)
            val closeThread = {
                if (threadClosed.compareAndSet(false, true)) {
                    pixelCopyThread.quitSafely()
                }
            }

            // Safety net: if the vendor PixelCopy implementation never fires the
            // callback (seen on some OEMs), release the thread after a timeout.
            val timeoutRunnable = Runnable {
                if (callbackFired.compareAndSet(false, true)) {
                    Log.w(TAG, "PixelCopy timed out after $PIXEL_COPY_TIMEOUT_MS ms")
                    Toast.makeText(
                        this@OpenCameraActivity,
                        "Screenshot olinmadi",
                        Toast.LENGTH_SHORT
                    ).show()
                    closeThread()
                }
            }
            mainHandler.postDelayed(timeoutRunnable, PIXEL_COPY_TIMEOUT_MS)

            android.view.PixelCopy.request(view, bitmap, { copyResult ->
                if (!callbackFired.compareAndSet(false, true)) {
                    // Timed out already — bitmap is considered stale, drop it.
                    return@request
                }
                mainHandler.removeCallbacks(timeoutRunnable)
                try {
                    if (copyResult == android.view.PixelCopy.SUCCESS) {
                        runOnUiThread { saveScreenshot(bitmap) }
                    } else {
                        runOnUiThread {
                            Toast.makeText(this@OpenCameraActivity, R.string.screenshot_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                } finally {
                    closeThread()
                }
            }, pixelCopyHandler)
        } catch (e: Exception) {
            handlerThread?.quitSafely()
            Log.e(TAG, "PixelCopy request failed", e)
            Toast.makeText(this, R.string.screenshot_failed, Toast.LENGTH_SHORT).show()
        }
    }
    
    private fun saveScreenshot(bitmap: android.graphics.Bitmap) {
        try {
            val filename = "AstronomyAR_${System.currentTimeMillis()}.jpg"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveScreenshotScopedStorage(bitmap, filename)
            } else {
                @Suppress("DEPRECATION")
                saveScreenshotLegacy(bitmap, filename)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error saving screenshot", e)
            Toast.makeText(this, R.string.screenshot_save_error, Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveScreenshotScopedStorage(bitmap: android.graphics.Bitmap, filename: String) {
        val contentValues = android.content.ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, filename)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AstronomyAR")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
        if (uri == null) {
            Toast.makeText(this, R.string.screenshot_save_error, Toast.LENGTH_SHORT).show()
            return
        }
        contentResolver.openOutputStream(uri)?.use { outputStream ->
            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, outputStream)
        }
        Toast.makeText(this, R.string.screenshot_saved, Toast.LENGTH_SHORT).show()
    }

    @Suppress("DEPRECATION")
    private fun saveScreenshotLegacy(bitmap: android.graphics.Bitmap, filename: String) {
        val picturesDir = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_PICTURES
        )
        val targetDir = File(picturesDir, "AstronomyAR").apply { mkdirs() }
        val file = File(targetDir, filename)
        FileOutputStream(file).use { outputStream ->
            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, outputStream)
        }
        // Make the image appear in the Gallery immediately.
        MediaStore.Images.Media.insertImage(contentResolver, file.absolutePath, filename, null)
        Toast.makeText(this, R.string.screenshot_saved, Toast.LENGTH_SHORT).show()
    }

    private fun tryAutoPlaceModel() {
        if (!::sceneView.isInitialized) return
        if (!autoPlaceRequested || autoPlaceDone || file == null) return
        if (!checkCameraPermission()) return

        val session = sceneView.session ?: return
        if (session.getAllTrackables(Plane::class.java).isNotEmpty()) {
             autoPlaceDone = true
             placeModelInAir()
        }
    }
}
