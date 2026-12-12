package com.ntscandroid.app

import android.Manifest
import android.app.AlertDialog
import android.app.Dialog
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CameraCharacteristics
import android.media.SoundPool
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Range
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import java.nio.ByteBuffer
import java.io.File
import java.io.FileOutputStream
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {
    private var nativeHandle = 0L
    private var ntscrtHandle = 0L
    @Volatile private var ntscrtFrame = 0L
    private var ntscrtShaderDirectory = ""
    private var ntscrtSchema: JSONObject? = null
    private var ntscrtInitError: String? = null
    private var ntscrtSchemaError: String? = null
    private var ntscrtLookError: String? = null
    private var activeNtscrtLook = defaultNtscrtLook()
    private val ntscrtLookStates = LinkedHashMap<String, JSONObject>()
    @Volatile private var activeNtscrtLookKey = "NTSC · Default"
    private val ntscrtApplyHandler = Handler(Looper.getMainLooper())
    private var pendingNtscrtApply: Runnable? = null
    private val ntscrtPersistHandler = Handler(Looper.getMainLooper())
    private var pendingNtscrtPersist: Runnable? = null
    private val ntscrtUpdateExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var ntscrtPendingLookJson = ""
    @Volatile private var ntscrtPendingLookKey = "NTSC · Default"
    @Volatile private var ntscrtApplyRevision = 0L
    @Volatile private var ntscrtLastApplyMs = 0L
    private var ntscrtApplyScheduled = false
    private var lookBeforeNightshot: JSONObject? = null
    private var lookBeforeNightshotKey = ""
    private val frameStore = FrameStore()
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var reusableFrame: ByteBuffer? = null
    private var reusableNtscrtFrame: ByteBuffer? = null
    @Volatile private var outputWidth = 0
    @Volatile private var outputHeight = 0
    @Volatile private var videoRecorder: VideoRecorder? = null
    @Volatile private var photoRequested = false
    @Volatile private var recordingActive = false
    @Volatile private var recordingStartedAtMs = 0L

    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null
    private var availableCameras: List<CameraInfo> = emptyList()
    private var selectedCameraIndex = 0
    private val requestedSizes = arrayOf(Size(480, 360), Size(640, 480))
    private val resolutionLabels = arrayOf("WGA 360P · 4:3", "VGA 480P · 4:3")
    private var resolutionIndex = 1
    private var targetFps = 30
    private var activeTargetFps = 30
    private var activeResolutionIndex = 1

    @Volatile private var zoomTarget = 1f
    @Volatile private var trackingLevel = 0.35f
    @Volatile private var noiseLevel = 0.35f
    @Volatile private var osdMode = VhsFrameProcessor.OSD_FULL
    @Volatile private var nightVisionActive = false
    @Volatile private var fisheyeEnabled = false
    @Volatile private var fisheyeStrength = 0.12f
    @Volatile private var flashNightSeparate = true
    private var resetPromptOpen = false
    @Volatile private var flashEnabled = false
    private var videoMode = false
    private var filterIndex = 1
    private var tapeAmbienceEnabled = true

    private lateinit var frameProcessor: VhsFrameProcessor
    private val tapeAudio = VhsTapeAudio()
    private val zoomHandler = Handler(Looper.getMainLooper())
    private var soundPool: SoundPool? = null
    private var clickSound = 0
    private var shutterSound = 0

    private lateinit var glView: GLSurfaceView
    private lateinit var glRenderer: FrameRenderer
    private lateinit var cameraSwitchButton: VhsButton
    private lateinit var flashButton: VhsButton
    private lateinit var nightVisionButton: VhsButton
    private lateinit var osdButton: VhsButton
    private lateinit var fpsButton: VhsButton
    private lateinit var resolutionButton: VhsButton
    private lateinit var captureButton: VhsButton
    private lateinit var videoModeButton: VhsButton
    private lateinit var photoModeButton: VhsButton
    private lateinit var filterButton: VhsButton
    private lateinit var zoomReadout: TextView

    private val parameterIds = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 11)
    private val parameterNames = arrayOf(
        "Snow", "Luma smear", "Composite noise", "Chroma noise", "Chroma phase noise",
        "Head switching", "Tracking noise", "Edge wave", "Ringing", "Chroma loss", "VHS sharpen"
    )
    private val parameterValues = floatArrayOf(0.25f, 0.50f, 0.35f, 0.35f, 0.25f, 0.35f, 0f, 0.15f, 0.40f, 0.05f, 0.15f)
    private val sliders = ArrayList<SeekBar>()

    private data class Preset(val name: String, val values: FloatArray, val tape: Int)
    private val presets = listOf(
        Preset("Clean NTSC", floatArrayOf(0.10f, 0.30f, 0.15f, 0.10f, 0.05f, 0f, 0f, 0f, 0.30f, 0f, 0f), 0),
        Preset("VHS SP", floatArrayOf(0.25f, 0.50f, 0.35f, 0.35f, 0.25f, 0.35f, 0f, 0.15f, 0.40f, 0.05f, 0.15f), 1),
        Preset("VHS LP worn", floatArrayOf(0.40f, 0.60f, 0.50f, 0.50f, 0.40f, 0.60f, 0.35f, 0.35f, 0.50f, 0.15f, 0.20f), 2),
        Preset("Broken tape", floatArrayOf(0.60f, 0.80f, 0.65f, 0.65f, 0.60f, 0.90f, 0.80f, 0.70f, 0.70f, 0.35f, 0.30f), 3)
    )

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.CAMERA] == true || hasPermission(Manifest.permission.CAMERA)) startCamera()
        else toast("Camera permission is required")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            )

        loadSavedSettings()
        nativeHandle = NtscNative.create()
        ntscrtShaderDirectory = prepareNtscrtAssets()
        ntscrtInitError = null
        ntscrtSchemaError = null
        ntscrtHandle = try { NtscrtNative.nativeCreate(ntscrtShaderDirectory) } catch (error: Throwable) { ntscrtInitError = error.message ?: error.toString(); 0L }
        ntscrtSchema = try { JSONObject(NtscrtNative.nativeDescribe(ntscrtShaderDirectory)) } catch (error: Throwable) { ntscrtSchemaError = error.message ?: error.toString(); null }
        if (ntscrtHandle != 0L) NtscrtNative.nativeSetLook(ntscrtHandle, activeNtscrtLook.toString())
        frameProcessor = VhsFrameProcessor(this)
        prepareUiSounds()
        buildUi()
        applyPreset(filterIndex)

        if (hasPermission(Manifest.permission.CAMERA)) startCamera()
        else permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
    }

    override fun onResume() {
        super.onResume()
        if (::glView.isInitialized) glView.onResume()
        if (tapeAmbienceEnabled) tapeAudio.start()
        updateNightShotHardwareState()
    }

    override fun onPause() {
        flashEnabled = false
        setTorch(false)
        persistNtscrtLookStates()
        if (::flashButton.isInitialized) updateFlashUi()
        stopRecording()
        tapeAudio.stop()
        if (::glView.isInitialized) glView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        cameraProvider?.unbindAll()
        tapeAudio.stop()
        try { soundPool?.release() } catch (_: Exception) { }
        soundPool = null
        persistNtscrtLookStates()
        ntscrtApplyHandler.removeCallbacksAndMessages(null)
        pendingNtscrtApply = null
        ntscrtPersistHandler.removeCallbacksAndMessages(null)
        pendingNtscrtPersist = null

        // Stop the frame producer before releasing its bitmap and native renderer.
        cameraExecutor.shutdown()
        try { cameraExecutor.awaitTermination(4, TimeUnit.SECONDS) } catch (_: InterruptedException) { }
        ntscrtUpdateExecutor.shutdown()
        try { ntscrtUpdateExecutor.awaitTermination(4, TimeUnit.SECONDS) } catch (_: InterruptedException) { }

        if (::frameProcessor.isInitialized) frameProcessor.release()
        if (ntscrtHandle != 0L) NtscrtNative.nativeDestroy(ntscrtHandle)
        ntscrtHandle = 0L
        if (nativeHandle != 0L) NtscNative.destroy(nativeHandle)
        nativeHandle = 0L
        super.onDestroy()
    }

    private fun prepareUiSounds() {
        soundPool = SoundPool.Builder().setMaxStreams(3).build()
        clickSound = soundPool?.load(this, R.raw.vhs_click, 1) ?: 0
        shutterSound = soundPool?.load(this, R.raw.vhs_shutter, 1) ?: 0
    }

    private fun playClick() { if (clickSound != 0) soundPool?.play(clickSound, 0.45f, 0.45f, 1, 0, 1f) }
    private fun playShutter() { if (shutterSound != 0) soundPool?.play(shutterSound, 0.75f, 0.75f, 1, 0, 1f) }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            cameraProvider = future.get()
            refreshCameraList()
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun refreshCameraList() {
        availableCameras = cameraProvider?.availableCameraInfos ?: emptyList()
        if (availableCameras.isEmpty()) {
            if (::cameraSwitchButton.isInitialized) cameraSwitchButton.text = "NO CAM"
            return
        }
        selectedCameraIndex = selectedCameraIndex.coerceIn(0, availableCameras.lastIndex)
        updateCameraStatus()
    }

    private fun cameraId(info: CameraInfo): String = try { Camera2CameraInfo.from(info).cameraId } catch (_: Exception) { "?" }

    private fun updateCameraStatus() {
        val info = availableCameras.getOrNull(selectedCameraIndex) ?: return
        val facing = when (info.lensFacing) {
            CameraSelector.LENS_FACING_BACK -> "BACK"
            CameraSelector.LENS_FACING_FRONT -> "FRONT"
            else -> "EXT"
        }
        cameraSwitchButton.text = "↔"
        cameraSwitchButton.contentDescription = "${facing} camera, ID ${cameraId(info)}"
    }

    private fun bindCamera() {
        val provider = cameraProvider ?: return
        refreshCameraList()
        val selected = availableCameras.getOrNull(selectedCameraIndex) ?: return
        val selectedId = cameraId(selected)
        val requestedRate = targetFps

        val supportedRanges = try {
            Camera2CameraInfo.from(selected).getCameraCharacteristic(
                CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
            )?.toList() ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        val hasExactRate = supportedRanges.any { it.lower == requestedRate && it.upper == requestedRate }
        if (!hasExactRate) {
            targetFps = activeTargetFps
            fpsButton.text = "$activeTargetFps\nFPS"
            toast("$requestedRate FPS is not exposed as a fixed Camera2 mode on this lens. Kept $activeTargetFps FPS.")
            return
        }
        if (requestedRate == 60 && resolutionIndex > 1) {
            targetFps = activeTargetFps
            resolutionIndex = activeResolutionIndex
            fpsButton.text = "$activeTargetFps\nFPS"
            resolutionButton.text = resolutionLabels[activeResolutionIndex]
            toast("RVHS uses WGA/VGA analysis sizes. Select a fixed 30 or 60 FPS mode supported by this camera.")
            return
        }

        val selector = CameraSelector.Builder().addCameraFilter { infos ->
            infos.filter { cameraId(it) == selectedId }
        }.build()

        val resolutionSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(
                    requestedSizes[resolutionIndex],
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                )
            )
            .build()

        fun createAnalysis(rate: Int): ImageAnalysis {
            val builder = ImageAnalysis.Builder()
                .setResolutionSelector(resolutionSelector)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            Camera2Interop.Extender(builder).setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(rate, rate)
            )
            return builder.build().also { useCase ->
                useCase.setAnalyzer(cameraExecutor) { image -> analyze(image) }
            }
        }

        provider.unbindAll()
        try {
            boundCamera = provider.bindToLifecycle(this, selector, createAnalysis(requestedRate))
            activeTargetFps = requestedRate
            activeResolutionIndex = resolutionIndex
            updateNightShotHardwareState()
            updateCameraStatus()
            fpsButton.text = "$activeTargetFps\nFPS"
            fpsButton.contentDescription = "Camera frame-rate target locked to $activeTargetFps FPS"
        } catch (error: Exception) {
            val failedRate = requestedRate
            targetFps = activeTargetFps
            resolutionIndex = activeResolutionIndex
            fpsButton.text = "$activeTargetFps\nFPS"
            resolutionButton.text = resolutionLabels[activeResolutionIndex]
            val reason = error.message ?: "unsupported mode"
            toast("Could not bind fixed $failedRate FPS at this resolution: " + reason)
            try {
                boundCamera = provider.bindToLifecycle(this, selector, createAnalysis(activeTargetFps))
                updateNightShotHardwareState()
                updateCameraStatus()
            } catch (restoreError: Exception) {
                toast("Camera restore failed: " + (restoreError.message ?: "unknown error"))
            }
        }
    }

    private fun analyze(image: ImageProxy) {
         try {
            val h = nativeHandle
            if (h == 0L && ntscrtHandle == 0L) return
            val plane = image.planes[0]
            val srcWidth = image.width
            val srcHeight = image.height
            val rotation = image.imageInfo.rotationDegrees
            val outWidth = if (rotation == 90 || rotation == 270) srcHeight else srcWidth
            val outHeight = if (rotation == 90 || rotation == 270) srcWidth else srcHeight

            var inputFrame = reusableFrame
            if (inputFrame == null || inputFrame.capacity() < outWidth * outHeight * 4) {
                inputFrame = ByteBuffer.allocateDirect(outWidth * outHeight * 4).order(ByteOrder.nativeOrder())
                reusableFrame = inputFrame
            }
            inputFrame.clear()
            val frontLens = availableCameras.getOrNull(selectedCameraIndex)?.lensFacing == CameraSelector.LENS_FACING_FRONT
            plane.buffer.position(0)

            // Rotate/mirror raw RGBA only. No NTSC filter is applied yet.
            val prepared = try {
                NtscrtNative.nativePrepareFrame(
                    plane.buffer, plane.rowStride, srcWidth, srcHeight, rotation, frontLens, inputFrame
                )
            } catch (_: Throwable) { false }

            if (prepared) {
                // Crop zoom and fisheye the camera pixels, then draw OSD last.
                // OSD remains fixed in the preview and is not barrel-distorted.
                frameProcessor.processInPlace(
                    inputFrame, outWidth, outHeight, zoomTarget, false, shouldUseLegacyNightGrade(), osdMode,
                    recordingActive, recordingStartedAtMs
                )

                // Apply the selected NTSCRT look to the complete composite,
                // including OSD. This runs after fisheye and crop zoom.
                var filteredFrame = reusableNtscrtFrame
                if (filteredFrame == null || filteredFrame.capacity() < outWidth * outHeight * 4) {
                    filteredFrame = ByteBuffer.allocateDirect(outWidth * outHeight * 4).order(ByteOrder.nativeOrder())
                }
                filteredFrame.clear()
                val ntscrtOk = ntscrtHandle != 0L && try {
                    NtscrtNative.nativeProcessPrepared(
                        ntscrtHandle, inputFrame, outWidth, outHeight,
                        filteredFrame, ntscrtFrame++, if (targetFps >= 60) 360 else 480
                    )
                } catch (_: Throwable) { false }

                val finalFrame: ByteBuffer
                if (ntscrtOk) {
                    finalFrame = filteredFrame
                    reusableNtscrtFrame = frameStore.swap(finalFrame, outWidth, outHeight)
                    reusableFrame = inputFrame
                } else {
                    // A failed GPU frame can still use legacy NTSC on the
                    // same composite rather than dropping the camera frame.
                    val legacyOk = h != 0L && NtscNative.process(
                        h, inputFrame, outWidth * 4, outWidth, outHeight, 0, false, filteredFrame
                    )
                    if (legacyOk) {
                        finalFrame = filteredFrame
                        reusableNtscrtFrame = frameStore.swap(finalFrame, outWidth, outHeight)
                        reusableFrame = inputFrame
                    } else {
                        finalFrame = inputFrame
                        reusableFrame = frameStore.swap(finalFrame, outWidth, outHeight)
                        reusableNtscrtFrame = filteredFrame
                    }
                }
                publishCameraFrame(finalFrame, outWidth, outHeight)
            } else {
                // Safe fallback if the NTSCRT shared library itself cannot load.
                val ok = h != 0L && NtscNative.process(
                    h, plane.buffer, plane.rowStride, srcWidth, srcHeight, rotation, frontLens, inputFrame
                )
                if (!ok) { reusableFrame = inputFrame; return }
                frameProcessor.processInPlace(
                    inputFrame, outWidth, outHeight, zoomTarget, false, shouldUseLegacyNightGrade(), osdMode,
                    recordingActive, recordingStartedAtMs
                )
                reusableFrame = frameStore.swap(inputFrame, outWidth, outHeight)
                publishCameraFrame(inputFrame, outWidth, outHeight)
            }
        } catch (_: Exception) {
        } finally {
            image.close()
        }
    }

    private fun publishCameraFrame(frame: ByteBuffer, width: Int, height: Int) {
        outputWidth = width
        outputHeight = height
        val recorder = videoRecorder
        if (recorder != null && recorder.matches(width, height)) {
            try {
                recorder.encodeFrame(frame.duplicate().apply { clear() })
            } catch (_: Exception) { }
        }
        if (photoRequested) {
            photoRequested = false
            savePhoto(frame.duplicate().apply { clear() }, width, height)
        }
        glView.requestRender()
    }

    private fun savePhoto(frame: ByteBuffer, width: Int, height: Int) {
        var bitmap: Bitmap? = null
        try {
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            frame.clear()
            bitmap.copyPixelsFromBuffer(frame)
            if (fisheyeEnabled) frameProcessor.applyFisheyeForPhoto(bitmap)
            val saved = MediaSaver.savePhoto(this, bitmap)
            runOnUiThread { toast(if (saved != null) "Photo saved to Pictures/NtscCam" else "Photo save failed") }
        } catch (e: Exception) {
            runOnUiThread { toast("Photo error: ${e.message}") }
        } finally {
            bitmap?.recycle()
        }
    }

    private fun capture() {
        playShutter()
        if (videoMode) {
            if (recordingActive) stopRecording() else startRecording()
        } else photoRequested = true
    }

    private fun startRecording() {
        val width = outputWidth
        val height = outputHeight
        if (width <= 0 || height <= 0) { toast("Camera is not ready yet"); return }
        if (!hasPermission(Manifest.permission.RECORD_AUDIO)) {
            permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
            toast("Allow microphone access to record audio, or grant it and press Record again.")
            return
        }
        setRecordingUi(true)
        cameraExecutor.execute {
            try {
                val r = VideoRecorder(this, width and -2, height and -2, true, targetFps) { Triple(false, fisheyeEnabled, fisheyeStrength) }
                r.start()
                videoRecorder = r
                recordingStartedAtMs = System.currentTimeMillis()
                recordingActive = true
            } catch (e: Exception) {
                recordingActive = false
                runOnUiThread { setRecordingUi(false); toast("Record start failed: ${e.message}") }
            }
        }
    }

    private fun stopRecording() {
        if (!recordingActive && videoRecorder == null) return
        recordingActive = false
        cameraExecutor.execute {
            val old = videoRecorder ?: return@execute
            videoRecorder = null
            try { old.stop() } catch (_: Exception) { }
            runOnUiThread { setRecordingUi(false); toast("Video saved to Movies/NtscCam") }
        }
    }

    private fun setRecordingUi(active: Boolean) {
        captureButton.text = if (active) "■" else "●"
        captureButton.stateStyle(active, VhsPalette.red)
        resolutionButton.isEnabled = !active
        cameraSwitchButton.isEnabled = !active
        fpsButton.isEnabled = !active
    }

    private fun applyPreset(index: Int) {
        filterIndex = index.mod(presets.size)
        val preset = presets[filterIndex]
        for (i in parameterIds.indices) {
            parameterValues[i] = preset.values[i]
            if (nativeHandle != 0L) NtscNative.setParam(nativeHandle, parameterIds[i], parameterValues[i])
            sliders.getOrNull(i)?.progress = (parameterValues[i] * 100f).toInt()
        }
        trackingLevel = parameterValues[6]
        noiseLevel = parameterValues[2]
        if (nativeHandle != 0L) NtscNative.setParam(nativeHandle, 10, preset.tape.toFloat())
        filterButton.contentDescription = preset.name
    }

    private fun setTrackingNoise(track: Float, noise: Float) {
        trackingLevel = track.coerceIn(0f, 1f)
        noiseLevel = noise.coerceIn(0f, 1f)
        parameterValues[6] = trackingLevel
        parameterValues[2] = noiseLevel
        if (nativeHandle != 0L && ntscrtHandle == 0L) {
            NtscNative.setParam(nativeHandle, 6, trackingLevel)
            NtscNative.setParam(nativeHandle, 2, noiseLevel)
        }
        try {
            val root = JSONObject(activeNtscrtLook.toString())
            val glitch = root.optJSONObject("glitch") ?: JSONObject()
            val values = glitch.optJSONObject("values") ?: JSONObject()
            values.put("vcr", 1.0)
            values.put("tracking_offset", trackingLevel.toDouble() * 2.0 - 1.0)
            values.put("signal_strength", 1.0 - noiseLevel.toDouble())
            glitch.put("enabled", true).put("values", values)
            root.put("glitch", glitch)
            activeNtscrtLook = root
            ntscrtLookStates[activeNtscrtLookKey] = activeNtscrtLook
            scheduleNtscrtLookApply(0L)
            schedulePersistNtscrtLookStates()
        } catch (_: Throwable) { }
        sliders.getOrNull(6)?.progress = (trackingLevel * 100f).toInt()
        sliders.getOrNull(2)?.progress = (noiseLevel * 100f).toInt()
    }

    private fun applyZoom(value: Float) {
        zoomTarget = value.coerceIn(1f, 10f)
        if (::zoomReadout.isInitialized) zoomReadout.text = "ZOOM ROCKER"
    }

    private fun installZoomHold(view: View, direction: Float) {
        var runnable: Runnable? = null
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    playClick()
                    applyZoom(zoomTarget + direction * 0.04f)
                    val loop = object : Runnable {
                        override fun run() {
                            applyZoom(zoomTarget + direction * 0.035f)
                            zoomHandler.postDelayed(this, 35L)
                        }
                    }
                    runnable = loop
                    zoomHandler.postDelayed(loop, 140L)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    runnable?.let { zoomHandler.removeCallbacks(it) }
                    runnable = null
                    true
                }
                else -> true
            }
        }
    }

    private fun cycleOsd() {
        osdMode = when (osdMode) {
            VhsFrameProcessor.OSD_FULL -> VhsFrameProcessor.OSD_DATE_TIME
            VhsFrameProcessor.OSD_DATE_TIME -> VhsFrameProcessor.OSD_OFF
            else -> VhsFrameProcessor.OSD_FULL
        }
        osdButton.text = when (osdMode) {
            VhsFrameProcessor.OSD_FULL -> "OSD\n1"
            VhsFrameProcessor.OSD_DATE_TIME -> "OSD\n2"
            else -> "OSD\nOFF"
        }
        osdButton.stateStyle(osdMode != VhsFrameProcessor.OSD_OFF, VhsPalette.faceTop)
        playClick()
    }

    private fun isNtscrtNightshotActive(): Boolean =
        activeNtscrtLookKey.contains("nightshot", ignoreCase = true)

    private fun updateNightShotHardwareState() {
        // NightShot is a software look. It must not enable the visible LED or
        // request a longer exposure. Reset any compensation left by 1.9.
        setTorch(flashEnabled)
        setNightExposure(false)
        if (::flashButton.isInitialized) updateFlashUi()
        if (::nightVisionButton.isInitialized) updateNightVisionUi()
    }

    private fun shouldUseLegacyNightGrade(): Boolean =
        nightVisionActive && !(isNtscrtNightshotActive() && ntscrtHandle != 0L)

    private fun updateFlashUi() {
        if (!::flashButton.isInitialized) return
        flashButton.text = if (flashEnabled) "FLASH\nON" else "FLASH"
        flashButton.stateStyle(flashEnabled, VhsPalette.yellow)
    }

    private fun updateNightVisionUi() {
        if (!::nightVisionButton.isInitialized) return
        val active = nightVisionActive || isNtscrtNightshotActive()
        nightVisionButton.text = if (active) "NIGHT\nON" else "VISION"
        nightVisionButton.stateStyle(active, 0xFFB7E9B7.toInt())
    }

    private fun toggleFlash() {
        if (!flashEnabled && !torchSupported()) {
            toast("Flash is not available on this camera")
            return
        }
        flashEnabled = !flashEnabled
        if (!flashNightSeparate) nightVisionActive = flashEnabled
        updateNightShotHardwareState()
        saveSavedSettings()
        playClick()
    }

    private fun toggleNightVision() {
        if (isNtscrtNightshotActive()) {
            val restoreKey = lookBeforeNightshotKey.ifBlank { "NTSC · Default" }
            val restoreLook = lookBeforeNightshot ?: defaultNtscrtLook()
            setActiveNtscrtLook(JSONObject(restoreLook.toString()), restoreKey)
        } else {
            setActiveNtscrtLook(buildNightshotPlusLook(), "Sony NightShot Plus")
        }
        updateNightShotHardwareState()
        saveSavedSettings()
        playClick()
    }

    private fun setNightExposure(enabled: Boolean) {
        try {
            val camera = boundCamera ?: return
            val range = camera.cameraInfo.exposureState.exposureCompensationRange
            val index = if (enabled) range.upper else 0.coerceIn(range.lower, range.upper)
            camera.cameraControl.setExposureCompensationIndex(index)
        } catch (_: Throwable) { }
    }

    private fun setTorch(enabled: Boolean) {
        val supported = torchSupported()
        val active = enabled && supported
        try { boundCamera?.cameraControl?.enableTorch(active) } catch (_: Exception) { }
    }

    private fun torchSupported() = boundCamera?.cameraInfo?.hasFlashUnit() == true



    private fun schedulePersistNtscrtLookStates() {
        pendingNtscrtPersist?.let { ntscrtPersistHandler.removeCallbacks(it) }
        val task = Runnable {
            pendingNtscrtPersist = null
            persistNtscrtLookStates()
        }
        pendingNtscrtPersist = task
        ntscrtPersistHandler.postDelayed(task, 400L)
    }

    private fun persistNtscrtLookStates() {
        pendingNtscrtPersist?.let { ntscrtPersistHandler.removeCallbacks(it) }
        pendingNtscrtPersist = null
        try {
            val snapshot = JSONObject()
            for ((key, look) in ntscrtLookStates) snapshot.put(key, JSONObject(look.toString()))
            snapshot.put(activeNtscrtLookKey, JSONObject(activeNtscrtLook.toString()))
            val editor = getSharedPreferences("rvhs_settings", MODE_PRIVATE).edit()
                .putString("ntscrt_look_states", snapshot.toString())
                .putString("ntscrt_active_look_key", activeNtscrtLookKey)
            val previous = lookBeforeNightshot
            if (previous != null && lookBeforeNightshotKey.isNotBlank()) {
                editor.putString("nightshot_previous_look", previous.toString())
                    .putString("nightshot_previous_look_key", lookBeforeNightshotKey)
            } else {
                editor.remove("nightshot_previous_look")
                    .remove("nightshot_previous_look_key")
            }
            editor.apply()
        } catch (_: Throwable) { }
    }

    private fun loadSavedSettings() {
        try {
            val p = getSharedPreferences("rvhs_settings", MODE_PRIVATE)
            flashNightSeparate = p.getBoolean("flash_night_separate", true)
            fisheyeEnabled = p.getBoolean("fisheye_enabled", false)
            fisheyeStrength = p.getFloat("fisheye_strength", 0.12f).coerceIn(0f, 0.35f)
            nightVisionActive = p.getBoolean("night_vision_enabled", false)
            tapeAmbienceEnabled = p.getBoolean("tape_ambience_enabled", true)
            val savedLooks = p.getString("ntscrt_look_states", null)
            if (!savedLooks.isNullOrBlank()) {
                try {
                    val stored = JSONObject(savedLooks)
                    val keys = stored.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val look = stored.optJSONObject(key) ?: continue
                        ntscrtLookStates[key] = JSONObject(look.toString())
                    }
                } catch (_: Throwable) { }
            }
            val savedActiveKey = p.getString("ntscrt_active_look_key", "NTSC · Default") ?: "NTSC · Default"
            lookBeforeNightshotKey = p.getString("nightshot_previous_look_key", "") ?: ""
            val previousLookJson = p.getString("nightshot_previous_look", null)
            lookBeforeNightshot = try { if (previousLookJson.isNullOrBlank()) null else JSONObject(previousLookJson) } catch (_: Throwable) { null }
            val savedActiveLook = ntscrtLookStates[savedActiveKey]
            if (savedActiveLook != null) {
                activeNtscrtLook = JSONObject(savedActiveLook.toString())
                activeNtscrtLookKey = savedActiveKey
            }
            if (::frameProcessor.isInitialized) frameProcessor.setFisheyeStrength(fisheyeStrength)
        } catch (_: Throwable) { }
    }

    private fun saveSavedSettings() {
        try {
            getSharedPreferences("rvhs_settings", MODE_PRIVATE).edit()
                .putBoolean("flash_night_separate", flashNightSeparate)
                .putBoolean("fisheye_enabled", fisheyeEnabled)
                .putFloat("fisheye_strength", fisheyeStrength)
                .putBoolean("night_vision_enabled", nightVisionActive)
                .putBoolean("tape_ambience_enabled", tapeAmbienceEnabled)
                .apply()
        } catch (_: Throwable) { }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.BLACK) }
        root.addView(buildLeftRail(), LinearLayout.LayoutParams(0, MATCH_PARENT, 0.12f))

        val center = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.BLACK) }
        val preview = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        glRenderer = FrameRenderer(frameStore)
        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setRenderer(glRenderer)
            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        }
        val touchSurface = TrackingGestureView(this, { trackingLevel to noiseLevel }) { track, noise -> setTrackingNoise(track, noise) }
        preview.addView(glView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        preview.addView(touchSurface, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        center.addView(preview, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        center.addView(buildAuxRail(), LinearLayout.LayoutParams(dp(60), MATCH_PARENT))
        root.addView(center, LinearLayout.LayoutParams(0, MATCH_PARENT, 0.76f))
        root.addView(buildRightRail(), LinearLayout.LayoutParams(0, MATCH_PARENT, 0.12f))
        setContentView(root)
        glRenderer.setEffects(false, fisheyeEnabled, fisheyeStrength)
    }

    private fun buildLeftRail(): View {
        val rail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(5), dp(4), dp(5))
            setBackgroundColor(VhsPalette.rail)
        }
        rail.addView(TextView(this).apply {
            text = "VHS\nCAM"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(40)))
        rail.addView(railLabel("CONFIG"), LinearLayout.LayoutParams(MATCH_PARENT, dp(18)))
        val config = VhsButton(this, "⚙").apply {
            textSize = 20f
            setOnClickListener { playClick(); showSettingsDialog() }
        }
        rail.addView(config, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { bottomMargin = dp(5) })
        rail.addView(railLabel("ZOOM"), LinearLayout.LayoutParams(MATCH_PARENT, dp(18)))

        val rocker = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF24262A.toInt())
                cornerRadius = dp(11).toFloat()
                setStroke(dp(2), 0xFF08090A.toInt())
            }
            setPadding(dp(3), dp(4), dp(3), dp(4))
        }
        val tele = VhsButton(this, "T").apply { textSize = 21f }
        val wide = VhsButton(this, "W").apply { textSize = 21f }
        installZoomHold(tele, +1f)
        installZoomHold(wide, -1f)
        rocker.addView(tele, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        rocker.addView(View(this).apply { setBackgroundColor(0xFF111214.toInt()) }, LinearLayout.LayoutParams(MATCH_PARENT, dp(1)))
        rocker.addView(wide, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        rail.addView(rocker, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        zoomReadout = TextView(this).apply {
            text = "T IN  /  W OUT"
            textSize = 7f
            gravity = Gravity.CENTER
            setTextColor(VhsPalette.muted)
            maxLines = 1
        }
        rail.addView(zoomReadout, LinearLayout.LayoutParams(MATCH_PARENT, dp(17)))
        return rail
    }

    private fun buildAuxRail(): View {
        val rail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(3), dp(5), dp(3), dp(5))
            setBackgroundColor(Color.BLACK)
        }
        osdButton = VhsButton(this, "OSD\n1").apply {
            textSize = 10f
            setOnClickListener { cycleOsd() }
        }
        rail.addView(osdButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { bottomMargin = dp(5) })

        val tune = VhsButton(this, "☷\nTUNE").apply {
            textSize = 10f
            setOnClickListener { playClick(); showTuneDialog() }
        }
        rail.addView(tune, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { bottomMargin = dp(5) })

        fpsButton = VhsButton(this, "30\nFPS").apply {
            textSize = 11f
            setOnClickListener {
                playClick()
                targetFps = if (targetFps == 30) 60 else 30
                fpsButton.text = if (targetFps == 60) "60\nFPS" else "30\nFPS"
                bindCamera()
            }
        }
        rail.addView(fpsButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { bottomMargin = dp(5) })

        resolutionButton = VhsButton(this, "VGA").apply {
            textSize = 13f
            setOnClickListener {
                playClick()
                resolutionIndex = (resolutionIndex + 1) % requestedSizes.size
                text = resolutionLabels[resolutionIndex]
                bindCamera()
            }
        }
        rail.addView(resolutionButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { bottomMargin = dp(5) })

        filterButton = VhsButton(this, "FILTER", 0xFF5CFF7A.toInt()).apply {
            textSize = 9f
            setOnClickListener { playClick(); showNtscrtFilterDialog() }
        }
        rail.addView(filterButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)))
        return rail
    }

    private fun buildRightRail(): View {
        val rail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(2), dp(3), dp(2), dp(3))
            setBackgroundColor(VhsPalette.rail)
        }

        rail.addView(railLabel("SWITCH"), LinearLayout.LayoutParams(MATCH_PARENT, dp(12)))
        cameraSwitchButton = VhsButton(this, "↔").apply {
            textSize = 20f
            setOnClickListener {
                playClick()
                if (availableCameras.isNotEmpty()) {
                    selectedCameraIndex = (selectedCameraIndex + 1) % availableCameras.size
                    bindCamera()
                }
            }
        }
        rail.addView(cameraSwitchButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { bottomMargin = dp(2) })

        rail.addView(railLabel("FLASH", VhsPalette.yellow), LinearLayout.LayoutParams(MATCH_PARENT, dp(12)))
        flashButton = VhsButton(this, "FLASH", VhsPalette.yellow).apply {
            textSize = 10f
            setOnClickListener { toggleFlash() }
        }
        rail.addView(flashButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { bottomMargin = dp(2) })

        rail.addView(railLabel("NIGHT"), LinearLayout.LayoutParams(MATCH_PARENT, dp(12)))
        nightVisionButton = VhsButton(this, "VISION", 0xFFB7E9B7.toInt()).apply {
            textSize = 10f
            setOnClickListener { toggleNightVision() }
        }
        rail.addView(nightVisionButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { bottomMargin = dp(3) })

        captureButton = VhsButton(this, "●").apply {
            textSize = 30f
            setTextColor(0xFF242424.toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(0xFFF4F4F4.toInt())
                setStroke(dp(3), 0xFF151619.toInt())
            }
            setOnClickListener { capture() }
        }
        rail.addView(captureButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { bottomMargin = dp(2) })

        rail.addView(railLabel("MODE"), LinearLayout.LayoutParams(MATCH_PARENT, dp(12)))
        val modes = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        videoModeButton = VhsButton(this, "▶").apply {
            textSize = 15f
            setOnClickListener { videoMode = true; updateModeButtons(); playClick() }
        }
        photoModeButton = VhsButton(this, "▣").apply {
            textSize = 15f
            setOnClickListener { videoMode = false; updateModeButtons(); playClick() }
        }
        modes.addView(videoModeButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(2) })
        modes.addView(photoModeButton, LinearLayout.LayoutParams(0, dp(48), 1f))
        rail.addView(modes, LinearLayout.LayoutParams(MATCH_PARENT, dp(50)))
        updateFlashUi()
        updateNightVisionUi()
        updateModeButtons()
        return rail
    }

    private fun updateModeButtons() {
        if (!::videoModeButton.isInitialized || !::photoModeButton.isInitialized) return
        videoModeButton.stateStyle(videoMode, VhsPalette.faceTop)
        photoModeButton.stateStyle(!videoMode, VhsPalette.faceTop)
        captureButton.contentDescription = if (videoMode) "Start or stop recording" else "Take photo"
    }

    private fun showTuneDialog() {
        val name = activeNtscrtLookKey.lowercase(Locale.US)
        val stage = when {
            name.contains("nightshot") -> "digital"
            activeNtscrtLook.optJSONObject("shader")?.optBoolean("enabled", false) == true -> "shader"
            activeNtscrtLook.optJSONObject("glitch")?.optBoolean("enabled", false) == true -> "glitch"
            activeNtscrtLook.optJSONObject("digital")?.optBoolean("enabled", false) == true -> "digital"
            else -> "ntsc"
        }
        showFilterSheet(stage)
    }

    private fun showLegacyTuneDialog() { }

    private fun showSettingsDialog() {
        val dialog = Dialog(this)
        val density = resources.displayMetrics.density
        fun d(v: Int) = (v * density).toInt()
        fun text(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
            this.text = value
            textSize = size
            setTextColor(color)
            typeface = android.graphics.Typeface.create(
                "sans-serif-condensed",
                if (bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
            )
        }
        fun button(value: String) = Button(this).apply {
            text = value
            isAllCaps = false
            textSize = 13f
            minHeight = d(48)
            setTextColor(0xFF5CFF7A.toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF24272B.toInt())
                cornerRadius = d(12).toFloat()
                setStroke(d(1), 0xFF41484A.toInt())
            }
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(16), d(12), d(16), d(12))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xF217181B.toInt())
                cornerRadius = d(22).toFloat()
                setStroke(d(1), 0xFF5CFF7A.toInt())
            }
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(text("Setting", 22f, Color.WHITE, true), LinearLayout.LayoutParams(0, d(48), 1f))
        val close = button("×").apply { textSize = 22f; minWidth = d(48); setOnClickListener { dialog.dismiss() } }
        header.addView(close, LinearLayout.LayoutParams(d(48), d(48)))
        root.addView(header)

        val scroll = ScrollView(this)
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(rows)
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        fun section(name: String) {
            rows.addView(text(name, 13f, 0xFF8FAE99.toInt(), true).apply {
                setPadding(0, d(15), 0, d(5))
            })
        }
        fun divider() {
            rows.addView(View(this).apply { setBackgroundColor(0xFF353A3D.toInt()) },
                LinearLayout.LayoutParams(MATCH_PARENT, d(1)))
        }
        fun toggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit): Switch {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = d(58)
                setPadding(d(2), d(5), d(2), d(5))
            }
            val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            labels.addView(text(title, 15f, Color.WHITE, true))
            labels.addView(text(subtitle, 11f, 0xFF9AA5A6.toInt()))
            row.addView(labels, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            val sw = Switch(this).apply {
                isChecked = checked
                contentDescription = title
                setOnCheckedChangeListener { _, value -> onChange(value) }
            }
            row.addView(sw)
            row.setOnClickListener { sw.isChecked = !sw.isChecked }
            rows.addView(row)
            divider()
            return sw
        }

        section("Camera")
        toggleRow("Flash and Night Vision separate", "Bật hai chế độ độc lập với nhau", flashNightSeparate) {
            flashNightSeparate = it
            if (!it) {
                flashEnabled = nightVisionActive
                updateNightShotHardwareState()
                updateFlashUi()
            }
            updateNightVisionUi()
            saveSavedSettings()
        }
        toggleRow("Fisheye", "Hiệu ứng mắt cá GPU cho preview/video; ảnh tĩnh xử lý khi chụp", fisheyeEnabled) {
            fisheyeEnabled = it
            glRenderer.setEffects(false, fisheyeEnabled, fisheyeStrength)
            if (::frameProcessor.isInitialized) frameProcessor.setFisheyeStrength(fisheyeStrength)
            saveSavedSettings()
        }
        val strengthRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(d(2), d(7), d(2), d(7)) }
        val strengthHeader = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        strengthHeader.addView(text("Strength", 13f, Color.WHITE, true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val strengthValue = text((fisheyeStrength * 100f).toInt().toString(), 12f, 0xFF5CFF7A.toInt(), true)
        strengthHeader.addView(strengthValue)
        strengthRow.addView(strengthHeader)
        val strengthSlider = SeekBar(this).apply {
            max = 35
            progress = (fisheyeStrength * 100f).toInt().coerceIn(0, 35)
            minHeight = d(44)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    fisheyeStrength = value / 100f
                    strengthValue.text = value.toString()
                    frameProcessor.setFisheyeStrength(fisheyeStrength)
                    glRenderer.setEffects(false, fisheyeEnabled, fisheyeStrength)
                    saveSavedSettings()
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }
        strengthRow.addView(strengthSlider)
        strengthRow.visibility = if (fisheyeEnabled) View.VISIBLE else View.GONE
        // Keep the Strength control directly under the Fisheye switch.
        val fisheyeRow = rows.getChildAt(rows.childCount - 2)
        rows.removeView(strengthRow)
        rows.addView(strengthRow, rows.indexOfChild(fisheyeRow) + 1)
        val fisheyeContainer = fisheyeRow as? LinearLayout
        fisheyeContainer?.setOnClickListener {
            val sw = fisheyeContainer.getChildAt(1) as? Switch
            sw?.isChecked = !(sw?.isChecked ?: fisheyeEnabled)
        }
        val fisheyeSwitch = fisheyeContainer?.getChildAt(1) as? Switch
        fisheyeSwitch?.setOnCheckedChangeListener { _, enabled ->
            fisheyeEnabled = enabled
            glRenderer.setEffects(false, fisheyeEnabled, fisheyeStrength)
            strengthRow.visibility = if (enabled) View.VISIBLE else View.GONE
            saveSavedSettings()
        }

        section("Look")
        toggleRow("VHS tape ambience", "Hạt băng và tiếng rè nhẹ", tapeAmbienceEnabled) {
            tapeAmbienceEnabled = it
            if (it) tapeAudio.start() else tapeAudio.stop()
            saveSavedSettings()
        }
        val resetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = d(56)
        }
        resetRow.addView(text("↺   Reset Tracking + Noise", 15f, Color.WHITE, true),
            LinearLayout.LayoutParams(0, d(56), 1f))
        val reset = button("RESET")
        resetRow.addView(reset, LinearLayout.LayoutParams(d(86), d(48)))
        rows.addView(resetRow)
        val confirmRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            visibility = View.GONE
            setPadding(0, d(4), 0, d(6))
        }
        val confirmReset = button("Reset")
        val cancelReset = button("Cancel")
        confirmRow.addView(confirmReset, LinearLayout.LayoutParams(d(96), d(48)).apply { marginEnd = d(8) })
        confirmRow.addView(cancelReset, LinearLayout.LayoutParams(d(96), d(48)))
        rows.addView(confirmRow)
        reset.setOnClickListener { confirmRow.visibility = View.VISIBLE }
        cancelReset.setOnClickListener { confirmRow.visibility = View.GONE }
        confirmReset.setOnClickListener {
            resetTrackingAndNoise()
            confirmRow.visibility = View.GONE
            toast("Tracking + Noise reset")
        }
        divider()

        section("About")
        var aboutExpanded = false
        val aboutRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = d(52)
            gravity = Gravity.CENTER_VERTICAL
        }
        aboutRow.addView(text("About", 15f, Color.WHITE, true))
        val aboutText = text("RVHS · 1.7", 12f, 0xFF9AA5A6.toInt()).apply { visibility = View.GONE }
        aboutRow.addView(aboutText)
        aboutRow.setOnClickListener {
            aboutExpanded = !aboutExpanded
            aboutText.visibility = if (aboutExpanded) View.VISIBLE else View.GONE
        }
        rows.addView(aboutRow)
        var sheetTouchY = 0f
        root.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { sheetTouchY = event.rawY; true }
                MotionEvent.ACTION_UP -> {
                    val dismiss = event.rawY - sheetTouchY > d(80)
                    if (dismiss) dialog.dismiss()
                    dismiss
                }
                else -> false
            }
        }
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_ESCAPE && event.action == android.view.KeyEvent.ACTION_UP) {
                dialog.dismiss()
                true
            } else false
        }
        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setCancelable(true)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        dialog.window?.setDimAmount(0.20f)
        dialog.show()
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.86f).toInt(),
            (resources.displayMetrics.heightPixels * 0.90f).toInt())
    }

    private fun resetTrackingAndNoise() {
        setTrackingNoise(0f, 0.15f)
        try {
            val root = JSONObject(activeNtscrtLook.toString())
            val glitch = root.optJSONObject("glitch") ?: JSONObject()
            val values = glitch.optJSONObject("values") ?: JSONObject()
            values.put("tracking_offset", 0.0)
                .put("signal_strength", 1.0)
                .put("head_switch", 0.0)
                .put("head_wear", 0.0)
            glitch.put("enabled", true).put("values", values)
            root.put("glitch", glitch)
            activeNtscrtLook = root
            ntscrtLookStates[activeNtscrtLookKey] = JSONObject(root.toString())
            scheduleNtscrtLookApply(0L)
        } catch (_: Throwable) { }
    }




    private fun prepareNtscrtAssets(): String {
        val root = File(filesDir, "ntscrt")
        fun copyTree(assetPath: String, dest: File) {
            val children = try { assets.list(assetPath) ?: emptyArray() } catch (_: Exception) { emptyArray() }
            if (children.isNotEmpty()) {
                dest.mkdirs()
                for (child in children) copyTree("$assetPath/$child", File(dest, child))
            } else {
                try {
                    dest.parentFile?.mkdirs()
                    assets.open(assetPath).use { input -> FileOutputStream(dest).use { output -> input.copyTo(output) } }
                } catch (_: Exception) { }
            }
        }
        copyTree("ntscrt/shaders", File(root, "shaders"))
        copyTree("ntscrt/presets", File(root, "presets"))
        return File(root, "shaders").absolutePath
    }

    private fun scheduleNtscrtLookApply(delayMs: Long = 0L) {
        ntscrtPendingLookJson = try { activeNtscrtLook.toString() } catch (_: Exception) { return }
        ntscrtPendingLookKey = activeNtscrtLookKey
        ntscrtApplyRevision += 1L
        if (ntscrtApplyScheduled) return
        ntscrtApplyScheduled = true
        val elapsed = System.currentTimeMillis() - ntscrtLastApplyMs
        val throttle = (34L - elapsed).coerceAtLeast(0L)
        val wait = maxOf(delayMs, throttle)
        val task = Runnable {
            ntscrtApplyScheduled = false
            val key = ntscrtPendingLookKey
            val raw = ntscrtPendingLookJson
            val revision = ntscrtApplyRevision
            val handle = ntscrtHandle
            if (key != activeNtscrtLookKey || handle == 0L) return@Runnable
            try {
                ntscrtUpdateExecutor.execute {
                    if (handle != ntscrtHandle || key != activeNtscrtLookKey ||
                        revision != ntscrtApplyRevision) return@execute
                    val ok = try { NtscrtNative.nativeSetLook(handle, raw) } catch (_: Throwable) { false }
                    ntscrtLastApplyMs = System.currentTimeMillis()
                    if (!ok) runOnUiThread { toast("NTSCRT could not apply this filter value") }
                }
            } catch (_: Exception) {
                runOnUiThread { toast("Filter update queue is unavailable") }
            }
        }
        pendingNtscrtApply = task
        ntscrtApplyHandler.postDelayed(task, wait)
    }

    private fun defaultNtscrtLook(): JSONObject = JSONObject()
        .put("version", 3)
        .put("ntsc", JSONObject().put("enabled", true).put("settings", JSONObject()))
        .put("downscale", JSONObject().put("enabled", false).put("width", 720).put("method", "nearest"))
        .put("digital", JSONObject().put("enabled", false).put("values", JSONObject()))
        .put("glitch", JSONObject().put("enabled", false).put("values", JSONObject()))
        .put("shader", JSONObject().put("enabled", false).put("preset", "glow_gauss").put("params", JSONObject()))

    private fun setActiveNtscrtLook(value: JSONObject, label: String) {
        val wasNightshot = isNtscrtNightshotActive()
        val nextNightshot = label.contains("nightshot", ignoreCase = true)
        try {
            ntscrtLookStates[activeNtscrtLookKey] = JSONObject(activeNtscrtLook.toString())
        } catch (_: Exception) { }

        if (nextNightshot && !wasNightshot) {
            lookBeforeNightshot = JSONObject(activeNtscrtLook.toString())
            lookBeforeNightshotKey = activeNtscrtLookKey
        }
        val restored = ntscrtLookStates[label] ?: value
        activeNtscrtLook = JSONObject(restored.toString())
        activeNtscrtLookKey = label
        ntscrtLookStates[label] = activeNtscrtLook

        if (nextNightshot) {
            nightVisionActive = true
        } else if (wasNightshot) {
            nightVisionActive = false
            lookBeforeNightshot = null
            lookBeforeNightshotKey = ""
        }

        scheduleNtscrtLookApply()
        schedulePersistNtscrtLookStates()
        filterButton.contentDescription = label
        filterButton.stateStyle(label != "NTSC · Default", 0xFF5CFF7A.toInt())
        updateNightShotHardwareState()
        toast(if (ntscrtHandle != 0L) label else "$label · NTSCRT unavailable")
    }

    private fun buildNightshotPlusLook(): JSONObject {
        val look = defaultNtscrtLook()
        // Neutral-colour CCD/low-light emulation. No green tint, forced flash,
        // artificial slow shutter, downscale or added VCR glitch stage.
        val digital = JSONObject()
            .put("frame_rate", targetFps.toDouble())
            .put("fields", 0.0)
            .put("sensor", 2.0)
            .put("smear", 0.12)
            .put("aliasing", 0.06)
            .put("sensor_noise", 0.18)
            .put("low_light_noise", 0.28)
            .put("noise_reduction", 0.42)
            .put("ccd_response", 0.86)
            .put("white_balance", 0.0)
            .put("tint", 0.0)
            .put("saturation", 0.72)
            .put("sharpening", 0.10)
            .put("sharpening_width", 1.0)
        look.put("digital", JSONObject().put("enabled", true).put("values", digital))
        look.put("downscale", JSONObject().put("enabled", false).put("width", 640).put("method", "nearest"))
        look.put("glitch", JSONObject().put("enabled", false).put("values", JSONObject()))
        return look
    }


    private fun showNtscrtFilterDialog() { showFilterSheet("ntsc") }

    private fun showFilterSheet(initialStage: String = "ntsc") {
        val dialog = Dialog(this)
        val density = resources.displayMetrics.density
        fun d(v: Int) = (v * density).toInt()
        val phosphor = 0xFF5CFF7A.toInt()
        val compactSheet = resources.configuration.screenHeightDp <= 440
        val muted = 0xFF9AA5A6.toInt()
        fun label(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            typeface = android.graphics.Typeface.create("sans-serif-condensed",
                if (bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
        fun sheetButton(value: String, active: Boolean = false) = Button(this).apply {
            text = value
            isAllCaps = false
            textSize = 11f
            minHeight = d(48)
            setTextColor(if (active) phosphor else 0xFFE4E8E6.toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(if (active) 0xFF24372A.toInt() else 0xFF24272B.toInt())
                cornerRadius = d(10).toFloat()
                setStroke(d(1), if (active) phosphor else 0xFF41484A.toInt())
            }
        }

        val originalLook = JSONObject(activeNtscrtLook.toString())
        val originalKey = activeNtscrtLookKey
        val originalNightshotPreviousLook = lookBeforeNightshot?.let { JSONObject(it.toString()) }
        val originalNightshotPreviousKey = lookBeforeNightshotKey
        val activeKey = activeNtscrtLookKey.lowercase(Locale.US)
        var currentStage = initialStage
        var currentCategory = 0
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(if (compactSheet) d(7) else d(12), if (compactSheet) d(6) else d(10), if (compactSheet) d(7) else d(12), if (compactSheet) d(6) else d(10))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xB817181B.toInt())
                cornerRadius = d(22).toFloat()
                setStroke(d(1), 0xFF3C5141.toInt())
            }
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(label("Filter", 22f, Color.WHITE, true), LinearLayout.LayoutParams(0, d(44), 1f))
        val close = sheetButton("×").apply { textSize = 22f; setOnClickListener { dialog.dismiss() } }
        header.addView(close, LinearLayout.LayoutParams(d(48), d(44)))
        root.addView(header)

        val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; }
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, d(5), d(8), 0)
        }
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; }
        val navScroll = ScrollView(this).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(nav, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        body.addView(navScroll, LinearLayout.LayoutParams(d(154), MATCH_PARENT))
        body.addView(right, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        root.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        val preview = FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x11000000)
                cornerRadius = d(12).toFloat()
                setStroke(d(1), 0xFF43504A.toInt())
            }
        }
        preview.addView(label("LIVE CAMERA  ·  ACTIVE FILTER", 11f, phosphor, true).apply {
            gravity = Gravity.TOP or Gravity.START
            setPadding(d(10), d(7), d(10), d(7))
        })
                if (compactSheet) preview.visibility = View.GONE
        right.addView(preview, LinearLayout.LayoutParams(MATCH_PARENT, if (compactSheet) d(48) else d(118)).apply { bottomMargin = if (compactSheet) d(3) else d(7) })

        val presetsScroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val presets = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        presetsScroll.addView(presets)
        right.addView(presetsScroll, LinearLayout.LayoutParams(MATCH_PARENT, if (compactSheet) d(38) else d(50)).apply { bottomMargin = if (compactSheet) d(2) else d(5) })

        val tabScroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabScroll.addView(tabs)
        right.addView(tabScroll, LinearLayout.LayoutParams(MATCH_PARENT, if (compactSheet) d(32) else d(44)))
        val controlsScroll = ScrollView(this)
        val controls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(d(4), d(3), d(4), d(8)) }
        controlsScroll.addView(controls)
        right.addView(controlsScroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        val footer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        val cancel = sheetButton("Cancel")
        val apply = sheetButton("Apply", true)
        footer.addView(cancel, LinearLayout.LayoutParams(d(104), d(48)).apply { marginEnd = d(8) })
        footer.addView(apply, LinearLayout.LayoutParams(d(112), d(48)))
        root.addView(footer, LinearLayout.LayoutParams(MATCH_PARENT, if (compactSheet) d(42) else d(50)))

        val categoryNames = arrayOf(
            "NTSC\nDefault",
            "NTSCRT Looks\n46 presets",
            "Digital Video\n6 formats",
            "Glitch / VCR\n37 controls",
            "CRT Shader\n7 shaders",
            "Sony NightShot\nPlus"
        )
        val categoryStages = arrayOf("ntsc", "ntsc", "digital", "glitch", "shader", "digital")
        fun setActive(value: JSONObject, key: String) {
            setActiveNtscrtLook(value, key)
            filterButton.stateStyle(true, phosphor)
            filterButton.setTextColor(phosphor)
        }
        lateinit var renderControls: (String) -> Unit
        fun showPresetChips(items: List<Pair<String, () -> Unit>>) {
            presets.removeAllViews()
            for ((name, action) in items) {
                val chip = sheetButton(name)
                presets.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, d(42)).apply { marginEnd = d(6) })
                chip.setOnClickListener { action() }
            }
        }
        fun schemaArray(key: String): JSONArray = ntscrtSchema?.optJSONArray(key) ?: JSONArray()
        fun jsonArrayNames(array: JSONArray, field: String): List<String> =
            (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.optString(field)?.takeIf { it.isNotBlank() } }

        fun selectStagePreset(category: Int, itemIndex: Int) {
            when (category) {
                0 -> {
                    currentStage = "ntsc"
                    setActive(defaultNtscrtLook(), "NTSC · Default")
                    showPresetChips(listOf("NTSC Default" to { renderControls("ntsc") }))
                }
                1 -> {
                    val names = try { assets.list("ntscrt/presets")?.filter { it.endsWith(".json") }?.sorted() ?: emptyList() } catch (_: Throwable) { emptyList() }
                    if (names.isEmpty()) { toast("NTSCRT preset assets missing"); return }
                    val name = names.getOrNull(itemIndex) ?: return
                    try {
                        val value = JSONObject(assets.open("ntscrt/presets/" + name).bufferedReader().use { it.readText() })
                        val key = name.removeSuffix(".json")
                        setActive(value, key)
                        currentStage = when {
                            value.optJSONObject("shader")?.optBoolean("enabled", false) == true -> "shader"
                            value.optJSONObject("glitch")?.optBoolean("enabled", false) == true -> "glitch"
                            value.optJSONObject("digital")?.optBoolean("enabled", false) == true -> "digital"
                            else -> "ntsc"
                        }
                        renderControls(currentStage)
                    } catch (e: Throwable) { toast("Preset load failed: " + (e.message ?: "invalid preset")) }
                }
                2 -> {
                    val formats = schemaArray("digitalFormats")
                    val item = formats.optJSONObject(itemIndex) ?: return
                    val value = defaultNtscrtLook()
                    value.put("digital", JSONObject().put("enabled", true).put("values", item.optJSONObject("values") ?: JSONObject()))
                    value.put("downscale", JSONObject().put("enabled", true).put("width", item.optInt("width", 640)).put("method", "nearest"))
                    val key = item.optString("name", "Digital Video")
                    currentStage = "digital"
                    setActive(value, key)
                    renderControls("digital")
                }
                3 -> {
                    val value = defaultNtscrtLook()
                    val vcr = JSONObject().put("vcr", 1.0).put("tracking_offset", 0.0)
                        .put("signal_strength", 1.0).put("head_switch", 0.2)
                    value.put("glitch", JSONObject().put("enabled", true).put("values", vcr))
                    currentStage = "glitch"
                    setActive(value, "Glitch / VCR")
                    renderControls("glitch")
                }
                4 -> {
                    val shaders = schemaArray("crtShaders")
                    val item = shaders.optJSONObject(itemIndex) ?: return
                    val params = item.optJSONArray("params") ?: JSONArray()
                    ntscrtSchema?.put("shader", params)
                    val value = defaultNtscrtLook()
                    value.put("shader", JSONObject().put("enabled", true)
                        .put("preset", item.optString("id")).put("params", JSONObject()))
                    value.put("downscale", JSONObject().put("enabled", true).put("width", 640).put("method", "nearest"))
                    currentStage = "shader"
                    setActive(value, item.optString("name", "CRT Shader"))
                    renderControls("shader")
                }
                5 -> {
                    currentStage = "digital"
                    setActive(buildNightshotPlusLook(), "Sony NightShot Plus")
                    renderControls("digital")
                }
            }
        }

        fun categoryPresets(index: Int) {
            when (index) {
                0 -> showPresetChips(listOf("NTSC Default" to { selectStagePreset(0, 0) }))
                1 -> {
                    val names = try { assets.list("ntscrt/presets")?.filter { it.endsWith(".json") }?.sorted() ?: emptyList() } catch (_: Throwable) { emptyList() }
                    showPresetChips(names.mapIndexed { i, name ->
                        name.removeSuffix(".json") to { selectStagePreset(1, i) }
                    })
                    if (names.isEmpty()) toast("No NTSCRT looks found")
                }
                2 -> {
                    val items = schemaArray("digitalFormats")
                    showPresetChips((0 until items.length()).map { i ->
                        val name = items.optJSONObject(i)?.optString("name", "Format " + (i + 1)) ?: "Format " + (i + 1)
                        name to { selectStagePreset(2, i) }
                    })
                }
                3 -> showPresetChips(listOf("VCR / Tracking" to { selectStagePreset(3, 0) }))
                4 -> {
                    val items = schemaArray("crtShaders")
                    showPresetChips((0 until items.length()).map { i ->
                        val name = items.optJSONObject(i)?.optString("name", "Shader " + (i + 1)) ?: "Shader " + (i + 1)
                        name to { selectStagePreset(4, i) }
                    })
                }
                5 -> showPresetChips(listOf("NightShot Plus" to { selectStagePreset(5, 0) }))
            }
        }

        renderControls = render@{ stage ->
            controls.removeAllViews()
            tabs.removeAllViews()
            currentStage = stage
            val nodes = schemaArray(stage)
            val all = ArrayList<JSONObject>()
            flattenNtscrtSchema(nodes, all)
            if (all.isEmpty()) {
                controls.addView(label("Controls unavailable for this stage.", 13f, muted))
                return@render
            }
            val grouped = all.groupBy { it.optString("group", it.optString("section", "General")).ifBlank { "General" } }
            val groupNames = grouped.keys.toList()
            var selectedGroup = groupNames.firstOrNull() ?: ""
            fun drawRows() {
                controls.removeAllViews()
                val entries = grouped[selectedGroup] ?: all
                for (item in entries) {
                    val id = item.optString("id")
                    if (id.isBlank()) continue
                    val desc = item.optString("description")
                    val ctl = item.optJSONObject("control")
                    val kind = ctl?.optString("type") ?: item.optString("type")
                    val def = item.optDouble("default", ctl?.optDouble("default", 0.0) ?: 0.0)
                    val valuesKey = if (stage == "shader") "params" else if (stage == "ntsc") "settings" else "values"
                    val current = activeNtscrtLook.optJSONObject(stage)?.optJSONObject(valuesKey) ?: JSONObject()
                    val value = current.optDouble(id, def)
                    val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    head.addView(label(item.optString("label", id), 13f, Color.WHITE, true),
                        LinearLayout.LayoutParams(0, d(30), 1f))
                    val output = label(String.format(Locale.US, "%.3f", value), 11f, phosphor, true)
                    head.addView(output)
                    controls.addView(head)
                    when (kind) {
                        "slider" -> {
                            val minValue = ctl?.optDouble("min", item.optDouble("min", 0.0)) ?: item.optDouble("min", 0.0)
                            val maxValue = ctl?.optDouble("max", item.optDouble("max", 1.0)) ?: item.optDouble("max", 1.0)
                            if (maxValue <= minValue) continue
                            val seek = SeekBar(this).apply {
                                max = 1000
                                progress = (((value - minValue) / (maxValue - minValue)).coerceIn(0.0, 1.0) * 1000).toInt()
                                minHeight = d(48)
                                contentDescription = item.optString("label", id)
                            }
                            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                                    if (!fromUser) return
                                    val v = minValue + (maxValue - minValue) * progress / 1000.0
                                    output.text = String.format(Locale.US, "%.3f %s", v, ctl?.optString("unit", "") ?: "")
                                    writeNtscrtValue(stage, id, v)
                                }
                                override fun onStartTrackingTouch(bar: SeekBar?) {}
                                override fun onStopTrackingTouch(bar: SeekBar?) {}
                            })
                            controls.addView(seek, LinearLayout.LayoutParams(MATCH_PARENT, d(48)))
                        }
                        "toggle" -> {
                            val check = Switch(this).apply {
                                isChecked = if (current.has(id)) current.optBoolean(id) else value >= 0.5
                                contentDescription = item.optString("label", id)
                            }
                            check.setOnCheckedChangeListener { _, checked ->
                                writeNtscrtValue(stage, id, if (stage == "ntsc") checked else if (checked) 1.0 else 0.0)
                            }
                            controls.addView(check)
                        }
                        "choice" -> {
                            val options = ctl?.optJSONArray("options") ?: item.optJSONArray("options") ?: JSONArray()
                            val pairs = (0 until options.length()).map { i ->
                                val opt = options.opt(i)
                                if (opt is JSONObject) opt.optString("label", "Option " + i) to opt.optDouble("value", i.toDouble())
                                else opt.toString() to i.toDouble()
                            }
                            if (pairs.isNotEmpty()) {
                                var position = pairs.indexOfFirst { kotlin.math.abs(it.second - value) < 0.0001 }.coerceAtLeast(0)
                                val choice = sheetButton(pairs[position].first)
                                choice.setOnClickListener {
                                    position = (position + 1) % pairs.size
                                    choice.text = pairs[position].first
                                    writeNtscrtValue(stage, id, pairs[position].second)
                                }
                                controls.addView(choice, LinearLayout.LayoutParams(MATCH_PARENT, d(42)))
                            }
                        }
                        "seed" -> {
                            var seed = value.toInt().coerceAtLeast(1)
                            val next = sheetButton("CASSETTE #" + seed + " · NEXT")
                            next.setOnClickListener {
                                seed++
                                next.text = "CASSETTE #" + seed + " · NEXT"
                                writeNtscrtValue(stage, id, seed.toDouble())
                            }
                            controls.addView(next, LinearLayout.LayoutParams(MATCH_PARENT, d(42)))
                        }
                    }
                    if (desc.isNotBlank()) controls.addView(label(desc, 10f, muted))
                    controls.addView(View(this).apply { setBackgroundColor(0xFF353A3D.toInt()) },
                        LinearLayout.LayoutParams(MATCH_PARENT, d(1)).apply { topMargin = d(3); bottomMargin = d(4) })
                }
            }
            for (group in groupNames) {
                val tab = sheetButton(group)
                tabs.addView(tab, LinearLayout.LayoutParams(WRAP_CONTENT, d(38)).apply { marginEnd = d(5) })
                tab.setOnClickListener {
                    selectedGroup = group
                    for (i in 0 until tabs.childCount) {
                        val child = tabs.getChildAt(i) as? Button ?: continue
                        val selected = child.text.toString() == group
                        child.setTextColor(if (selected) phosphor else Color.WHITE)
                        child.background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(if (selected) 0xFF24372A.toInt() else 0xFF24272B.toInt())
                            cornerRadius = d(10).toFloat()
                            setStroke(d(1), if (selected) phosphor else 0xFF41484A.toInt())
                        }
                    }
                    drawRows()
                }
            }
            drawRows()
        }

        lateinit var selectCategory: (Int) -> Unit
        selectCategory = { index ->
            currentCategory = index
            for (i in 0 until nav.childCount) {
                val child = nav.getChildAt(i) as? Button ?: continue
                val active = i == index
                child.setTextColor(if (active) phosphor else Color.WHITE)
                child.background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(if (active) 0xFF24372A.toInt() else 0xFF24272B.toInt())
                    cornerRadius = d(10).toFloat()
                    setStroke(d(1), if (active) phosphor else 0xFF41484A.toInt())
                }
            }
            categoryPresets(index)
            val keepCurrentTrial =
                (initialStage == "digital" && index == 2 && !activeKey.contains("nightshot")) ||
                (initialStage == "digital" && index == 5 && activeKey.contains("nightshot")) ||
                (initialStage == "glitch" && index == 3) ||
                (initialStage == "shader" && index == 4)
            if (keepCurrentTrial) {
                // TUNE must edit the exact active native look, never replace it with the first item.
                renderControls(initialStage)
            } else when (index) {
                0 -> selectStagePreset(0, 0)
                1 -> {
                    val names = try { assets.list("ntscrt/presets")?.filter { it.endsWith(".json") }?.sorted() ?: emptyList() } catch (_: Throwable) { emptyList() }
                    if (names.isNotEmpty()) selectStagePreset(1, names.indexOfFirst { it.removeSuffix(".json").equals(activeNtscrtLookKey, true) }.let { if (it < 0) 0 else it })
                }
                2 -> if (schemaArray("digitalFormats").length() > 0) selectStagePreset(2, 0) else renderControls("digital")
                3 -> selectStagePreset(3, 0)
                4 -> if (schemaArray("crtShaders").length() > 0) selectStagePreset(4, 0) else renderControls("shader")
                5 -> selectStagePreset(5, 0)
            }
        }

        val names = arrayOf("NTSC", "NTSCRT Looks", "Digital Video", "Glitch / VCR", "CRT Shader", "Sony NightShot Plus")
        for (i in names.indices) {
            val count = arrayOf("Default", "46 presets", "6 formats", "37 controls", "7 shaders", "CCD simulation")[i]
            val navButton = sheetButton(names[i] + "\n" + count)
            navButton.gravity = Gravity.CENTER_VERTICAL or Gravity.START
            navButton.textSize = 12f
            nav.addView(navButton, LinearLayout.LayoutParams(MATCH_PARENT, if (compactSheet) d(46) else d(54)).apply { bottomMargin = if (compactSheet) d(3) else d(5) })
            navButton.setOnClickListener { selectCategory(i) }
        }

        cancel.setOnClickListener {
            activeNtscrtLook = JSONObject(originalLook.toString())
            activeNtscrtLookKey = originalKey
            ntscrtLookStates[originalKey] = JSONObject(originalLook.toString())
            lookBeforeNightshot = originalNightshotPreviousLook?.let { JSONObject(it.toString()) }
            lookBeforeNightshotKey = originalNightshotPreviousKey
            nightVisionActive = isNtscrtNightshotActive()
            scheduleNtscrtLookApply(0L)
            schedulePersistNtscrtLookStates()
            updateNightShotHardwareState()
            filterButton.contentDescription = originalKey
            filterButton.stateStyle(originalKey != "NTSC · Default", phosphor)
            dialog.dismiss()
        }
        apply.setOnClickListener {
            ntscrtLookStates[activeNtscrtLookKey] = activeNtscrtLook
            schedulePersistNtscrtLookStates()
            filterButton.stateStyle(true, phosphor)
            dialog.dismiss()
        }
        dialog.setOnDismissListener {
            // A tap outside closes the trial sheet but preserves the previewed filter.
            if (!dialog.isShowing && activeNtscrtLookKey != originalKey) {
                ntscrtLookStates[activeNtscrtLookKey] = JSONObject(activeNtscrtLook.toString())
            }
        }
        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setCancelable(true)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        dialog.window?.setDimAmount(if (compactSheet) 0.05f else 0.12f)
        dialog.show()
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.94f).toInt(),
            (resources.displayMetrics.heightPixels * 0.96f).toInt())
        val initialCategory = when {
            initialStage == "shader" || activeKey.contains("crt") || activeKey.contains("shader") -> 4
            initialStage == "glitch" || activeKey.contains("glitch") || activeKey.contains("vcr") || activeKey.contains("tracking") -> 3
            activeKey.contains("nightshot") -> 5
            activeKey.contains("digital") || initialStage == "digital" -> 2
            else -> {
                val looks = try { assets.list("ntscrt/presets")?.filter { it.endsWith(".json") } ?: emptyList() } catch (_: Throwable) { emptyList() }
                if (looks.any { it.removeSuffix(".json").equals(activeNtscrtLookKey, true) }) 1 else 0
            }
        }
        selectCategory(initialCategory)
    }

    private fun showNtscrtPresetPicker() {
        val names = try { assets.list("ntscrt/presets")?.filter { it.endsWith(".json") }?.sorted() ?: emptyList() } catch (_: Exception) { emptyList() }
        if (names.isEmpty()) { toast("NTSCRT presets are missing"); return }
        AlertDialog.Builder(this).setTitle("NTSCRT LOOKS · ${names.size}")
            .setItems(names.map { it.removeSuffix(".json") }.toTypedArray()) { _, index ->
                try {
                    val raw = assets.open("ntscrt/presets/${names[index]}").bufferedReader().use { it.readText() }
                    val look = JSONObject(raw)
                    setActiveNtscrtLook(look, names[index].removeSuffix(".json"))
                } catch (e: Exception) { toast("Preset load failed: ${e.message}") }
            }.setNegativeButton("BACK", null).show()
    }

    private fun showNtscrtDigitalFormats() {
        val formats = ntscrtSchema?.optJSONArray("digitalFormats") ?: JSONArray()
        if (formats.length() == 0) { toast("Digital Video schema unavailable: " + (ntscrtSchemaError ?: "nativeDescribe returned no schema").take(90)); return }
        val items = Array(formats.length()) { i -> formats.optJSONObject(i)?.optString("name", "Format $i") ?: "Format $i" }
        AlertDialog.Builder(this).setTitle("DIGITAL VIDEO FORMAT")
            .setItems(items) { _, index ->
                val f = formats.optJSONObject(index) ?: return@setItems
                val look = defaultNtscrtLook()
                look.put("digital", JSONObject().put("enabled", true).put("values", f.optJSONObject("values") ?: JSONObject()))
                look.put("downscale", JSONObject().put("enabled", true).put("width", f.optInt("width", 640)).put("method", "nearest"))
                setActiveNtscrtLook(look, f.optString("name", "Digital Video"))
                showNtscrtStageControls("digital")
            }.setNegativeButton("BACK", null).show()
    }

    private fun showNtscrtShaderPicker() {
        val shaders = ntscrtSchema?.optJSONArray("crtShaders") ?: JSONArray()
        if (shaders.length() == 0) { toast("CRT shader list unavailable: " + (ntscrtSchemaError ?: "nativeDescribe returned no schema").take(90)); return }
        val items = Array(shaders.length()) { i -> shaders.optJSONObject(i)?.optString("name", "Shader $i") ?: "Shader $i" }
        AlertDialog.Builder(this).setTitle("CRT SHADER")
            .setItems(items) { _, index ->
                val shader = shaders.optJSONObject(index) ?: return@setItems
                ntscrtSchema?.put("shader", shader.optJSONArray("params") ?: JSONArray())
                val look = defaultNtscrtLook()
                look.put("shader", JSONObject().put("enabled", true).put("preset", shader.optString("id")).put("params", JSONObject()))
                look.put("downscale", JSONObject().put("enabled", true).put("width", 640).put("method", "nearest"))
                setActiveNtscrtLook(look, shader.optString("name", "CRT"))
                showNtscrtStageControls("shader")
            }.setNegativeButton("BACK", null).show()
    }

    private fun flattenNtscrtSchema(nodes: JSONArray, out: MutableList<JSONObject>) {
        for (i in 0 until nodes.length()) {
            val node = nodes.optJSONObject(i) ?: continue
            val kind = node.optString("type")
            if (kind == "group" || kind == "section") flattenNtscrtSchema(node.optJSONArray("children") ?: JSONArray(), out)
            else out.add(node)
        }
    }

    private fun writeNtscrtValue(stage: String, id: String, value: Any) {
        // Mutate only the active look. The state map keeps one independent JSON
        // object per look key; avoid serializing/copying the whole tree on every
        // SeekBar pixel while the user is dragging.
        val section = activeNtscrtLook.optJSONObject(stage) ?: JSONObject()
        val key = if (stage == "shader") "params" else if (stage == "ntsc") "settings" else "values"
        val values = section.optJSONObject(key) ?: JSONObject()
        values.put(id, value)
        section.put("enabled", true).put(key, values)
        activeNtscrtLook.put(stage, section)
        ntscrtLookStates[activeNtscrtLookKey] = activeNtscrtLook
        scheduleNtscrtLookApply(120L)
        schedulePersistNtscrtLookStates()
    }

    private fun showNtscrtStageControls(stage: String) {
        val schema = ntscrtSchema ?: run { toast("NTSCRT settings schema unavailable: " + (ntscrtSchemaError ?: "nativeDescribe returned no schema").take(90)); return }
        val nodes = schema.optJSONArray(stage) ?: JSONArray()
        val controls = ArrayList<JSONObject>()
        flattenNtscrtSchema(nodes, controls)
        if (controls.isEmpty()) { toast("No $stage controls found"); return }

        val section = activeNtscrtLook.optJSONObject(stage) ?: JSONObject()
        val valuesKey = if (stage == "shader") "params" else if (stage == "ntsc") "settings" else "values"
        val current = section.optJSONObject(valuesKey) ?: JSONObject()
        val scroll = ScrollView(this)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val grouped = controls.groupBy { it.optString("group", it.optString("section", "")) }
        for ((group, entries) in grouped) {
            if (group.isNotBlank()) list.addView(TextView(this).apply {
                text = group.uppercase(); textSize = 12f; setTextColor(VhsPalette.purple)
                setPadding(0, dp(12), 0, dp(4))
            })
            for (item in entries) {
                val id = item.optString("id")
                val label = item.optString("label", id)
                val control = item.optJSONObject("control")
                val type = control?.optString("type") ?: item.optString("type")
                val defaultValue = item.optDouble("default", control?.optDouble("default", 0.0) ?: 0.0)
                val value = current.optDouble(id, defaultValue)
                list.addView(TextView(this).apply { text = label; textSize = 12f; setTextColor(Color.WHITE) })
                when (type) {
                    "slider" -> {
                        val minValue = control?.optDouble("min", item.optDouble("min", 0.0)) ?: item.optDouble("min", 0.0)
                        val maxValue = control?.optDouble("max", item.optDouble("max", 1.0)) ?: item.optDouble("max", 1.0)
                        if (maxValue <= minValue) continue
                        val unit = control?.optString("unit", "") ?: ""
                        val valueText = TextView(this).apply { textSize = 10f; setTextColor(VhsPalette.muted) }
                        fun updateText(v: Double) { valueText.text = String.format(Locale.US, "%.3f %s", v, unit).trim() }
                        updateText(value)
                        list.addView(valueText)
                        val seek = SeekBar(this).apply {
                            max = 1000
                            minHeight = dp(44)
                            isEnabled = true
                            progress = (((value - minValue) / (maxValue - minValue)).coerceIn(0.0, 1.0) * 1000).toInt()
                        }
                        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                                if (!fromUser) return
                                val v = minValue + (maxValue - minValue) * progress / 1000.0
                                updateText(v)
                                writeNtscrtValue(stage, id, v)
                            }
                            override fun onStartTrackingTouch(bar: SeekBar?) {}
                            override fun onStopTrackingTouch(bar: SeekBar?) {}
                        })
                        list.addView(seek, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)))
                    }
                    "toggle" -> {
                        val check = CheckBox(this).apply {
                            text = "Enabled"; setTextColor(Color.WHITE)
                            isChecked = if (current.has(id)) current.optBoolean(id) else value >= 0.5
                        }
                        check.setOnCheckedChangeListener { _, checked ->
                            writeNtscrtValue(stage, id, if (stage == "ntsc") checked else if (checked) 1.0 else 0.0)
                        }
                        list.addView(check)
                    }
                    "choice" -> {
                        val options = control?.optJSONArray("options") ?: item.optJSONArray("options") ?: JSONArray()
                        val labels = ArrayList<String>()
                        val rawValues = ArrayList<Double>()
                        for (k in 0 until options.length()) {
                            val option = options.opt(k)
                            if (option is JSONObject) {
                                labels.add(option.optString("label", "Option $k"))
                                rawValues.add(option.optDouble("value", k.toDouble()))
                            } else {
                                labels.add(option.toString())
                                rawValues.add(k.toDouble())
                            }
                        }
                        if (labels.isNotEmpty()) {
                            var index = rawValues.indexOfFirst { kotlin.math.abs(it - value) < 0.0001 }.coerceAtLeast(0)
                            val choice = VhsButton(this, labels[index])
                            choice.setOnClickListener {
                                index = (index + 1) % labels.size
                                choice.text = labels[index]
                                writeNtscrtValue(stage, id, rawValues[index])
                            }
                            list.addView(choice, LinearLayout.LayoutParams(MATCH_PARENT, dp(40)))
                        }
                    }
                    "seed" -> {
                        var seed = value.toInt().coerceAtLeast(1)
                        val next = VhsButton(this, "CASSETTE #$seed · NEXT")
                        next.setOnClickListener { seed++; next.text = "CASSETTE #$seed · NEXT"; writeNtscrtValue(stage, id, seed.toDouble()) }
                        list.addView(next, LinearLayout.LayoutParams(MATCH_PARENT, dp(40)))
                    }
                }
                item.optString("description").takeIf { it.isNotBlank() }?.let { help ->
                    list.addView(TextView(this).apply { text = help; textSize = 10f; setTextColor(VhsPalette.muted) })
                }
            }
        }
        scroll.addView(list)
        AlertDialog.Builder(this).setTitle("NTSCRT · $stage CONTROLS")
            .setView(scroll).setPositiveButton("DONE", null).show()
    }

    private fun railLabel(textValue: String, color: Int = VhsPalette.text) = TextView(this).apply {
        text = textValue; gravity = Gravity.CENTER; setTextColor(color); textSize = 11f
        typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
        letterSpacing = 0.08f
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun hasPermission(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
