package com.threedphoto.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class MainActivity : ComponentActivity(), SensorEventListener {

    private lateinit var parallaxView: ParallaxView
    private lateinit var statusText: TextView
    private lateinit var gifButton: Button
    private lateinit var anaglyphButton: Button
    private lateinit var pngButton: Button

    private var layers: List<Layer> = emptyList()
    private var photoW = 0
    private var photoH = 0
    private var busy = false

    private var sensorManager: SensorManager? = null
    private var rotationSensor: Sensor? = null
    private var baseline: FloatArray? = null

    private var pendingExport: (() -> Unit)? = null

    private val pickPhoto = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) processPhoto(uri)
    }

    private val requestWritePermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            pendingExport?.invoke()
        } else {
            toast("Storage permission is needed to save on this Android version")
        }
        pendingExport = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        parallaxView = findViewById(R.id.parallaxView)
        statusText = findViewById(R.id.statusText)
        gifButton = findViewById(R.id.gifButton)
        anaglyphButton = findViewById(R.id.anaglyphButton)
        pngButton = findViewById(R.id.pngButton)

        findViewById<Button>(R.id.pickButton).setOnClickListener {
            pickPhoto.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        }
        findViewById<SeekBar>(R.id.depthSeek).setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seek: SeekBar?, progress: Int, fromUser: Boolean) {
                    parallaxView.depth = progress / 100f
                }
                override fun onStartTrackingTouch(seek: SeekBar?) {}
                override fun onStopTrackingTouch(seek: SeekBar?) {}
            },
        )
        gifButton.setOnClickListener { withStoragePermission { exportGif() } }
        anaglyphButton.setOnClickListener { withStoragePermission { exportAnaglyph() } }
        pngButton.setOnClickListener { withStoragePermission { exportPng() } }

        sensorManager = getSystemService(SensorManager::class.java)
        rotationSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    }

    override fun onResume() {
        super.onResume()
        val sm = sensorManager
        val sensor = rotationSensor
        if (sm != null && sensor != null) {
            sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    override fun onPause() {
        sensorManager?.unregisterListener(this)
        super.onPause()
    }

    // ---- Tilt input ---------------------------------------------------------

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR || layers.isEmpty()) return
        val rm = FloatArray(9)
        SensorManager.getRotationMatrixFromVector(rm, event.values)
        val ori = FloatArray(3)
        SensorManager.getOrientation(rm, ori)
        val base = baseline
        if (base == null) {
            baseline = ori.copyOf()
            return
        }
        val pitchDelta = ori[1] - base[1]
        val rollDelta = ori[2] - base[2]
        parallaxView.sensorX = (-rollDelta / 0.45f).coerceIn(-1f, 1f)
        parallaxView.sensorY = (pitchDelta / 0.45f).coerceIn(-1f, 1f)
        parallaxView.onSensorFrame()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // ---- Photo loading + layer building -------------------------------------

    private fun processPhoto(uri: Uri) {
        if (busy) return
        setBusy(true, "Loading photo…")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.Default) {
                val raw = loadBitmap(uri) ?: return@withContext null
                val scaled = scaleToMax(raw, 1100)
                val built = DepthEngine.buildLayers(scaled)
                Triple(scaled, built.layers, built.smartCutout)
            }
            setBusy(false, null)
            if (result == null) {
                statusText.text = "Could not load that photo"
                toast("Could not load that photo")
                return@launch
            }
            val (scaled, builtLayers, smart) = result
            layers = builtLayers
            photoW = scaled.width
            photoH = scaled.height
            baseline = null
            parallaxView.resetView()
            parallaxView.layers = builtLayers
            gifButton.isEnabled = true
            anaglyphButton.isEnabled = true
            pngButton.isEnabled = true
            statusText.text = if (smart) {
                "Smart cutout — tilt your phone or drag to look around"
            } else {
                "Depth mode (works on any image) — tilt your phone or drag"
            }
        }
    }

    private fun loadBitmap(uri: Uri): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= 28) {
                val source = ImageDecoder.createSource(contentResolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } else {
                val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                    ?: return null
                rotateFromExif(uri, bmp)
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun rotateFromExif(uri: Uri, bmp: Bitmap): Bitmap {
        return try {
            val orientation = contentResolver.openInputStream(uri)?.use { input ->
                ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL,
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                else -> return bmp
            }
            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
        } catch (e: Exception) {
            bmp
        }
    }

    private fun scaleToMax(bmp: Bitmap, maxDim: Int): Bitmap {
        val m = max(bmp.width, bmp.height)
        if (m <= maxDim) return bmp
        val s = maxDim.toFloat() / m
        return Bitmap.createScaledBitmap(
            bmp,
            max(1, (bmp.width * s).toInt()),
            max(1, (bmp.height * s).toInt()),
            true,
        )
    }

    // ---- Exports --------------------------------------------------------------

    private fun exportGif() {
        val current = layers
        if (current.isEmpty() || busy) return
        val depth = parallaxView.depth
        setBusy(true, "Making wiggle GIF…")
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.Default) {
                val gw = min(640, photoW)
                val gh = max(1, gw * photoH / max(1, photoW))
                val encoder = GifEncoder(gw, gh)
                val sequence = floatArrayOf(0f, 0.45f, 0.85f, 0.45f, 0f, -0.45f, -0.85f, -0.45f)
                for (o in sequence) {
                    val frame = ImageFx.composite(current, gw, gh, o, 0f, depth)
                    encoder.addFrame(frame, 90)
                }
                val bytes = ByteArrayOutputStream().also { encoder.encode(it) }.toByteArray()
                Exporter.saveBytes(this@MainActivity, bytes, fileBase(), "image/gif", "gif")
            }
            setBusy(false, null)
            toast(if (uri != null) "GIF saved to Pictures/3DPhoto" else "GIF save failed")
        }
    }

    private fun exportAnaglyph() {
        val current = layers
        if (current.isEmpty() || busy) return
        val depth = parallaxView.depth
        setBusy(true, "Making anaglyph…")
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.Default) {
                val left = ImageFx.composite(current, photoW, photoH, -0.9f, 0f, depth)
                val right = ImageFx.composite(current, photoW, photoH, 0.9f, 0f, depth)
                val ana = ImageFx.anaglyph(left, right)
                Exporter.saveBitmap(
                    this@MainActivity, ana, fileBase() + "_anaglyph",
                    Bitmap.CompressFormat.PNG, "image/png", "png",
                )
            }
            setBusy(false, null)
            toast(
                if (uri != null) "Anaglyph saved — view it with red/cyan glasses"
                else "Anaglyph save failed",
            )
        }
    }

    private fun exportPng() {
        val current = layers
        if (current.isEmpty() || busy) return
        val depth = parallaxView.depth
        val ox = parallaxView.currentOffsetX()
        val oy = parallaxView.currentOffsetY()
        setBusy(true, "Saving PNG…")
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.Default) {
                val still = ImageFx.composite(current, photoW, photoH, ox, oy, depth)
                Exporter.saveBitmap(
                    this@MainActivity, still, fileBase(),
                    Bitmap.CompressFormat.PNG, "image/png", "png",
                )
            }
            setBusy(false, null)
            toast(if (uri != null) "PNG saved to Pictures/3DPhoto" else "PNG save failed")
        }
    }

    // ---- Helpers --------------------------------------------------------------

    private fun withStoragePermission(action: () -> Unit) {
        if (Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            pendingExport = action
            requestWritePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            action()
        }
    }

    private fun setBusy(value: Boolean, message: String?) {
        busy = value
        if (message != null) statusText.text = message
        val ready = layers.isNotEmpty() && !value
        gifButton.isEnabled = ready
        anaglyphButton.isEnabled = ready
        pngButton.isEnabled = ready
    }

    private fun fileBase(): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return "3dphoto_$stamp"
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
