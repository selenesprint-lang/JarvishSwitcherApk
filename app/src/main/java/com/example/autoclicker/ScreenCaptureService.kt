package com.example.autoclicker

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File

class ScreenCaptureService : Service() {

    companion object {
        private const val TAG = "ScreenCapture"
        private const val CHANNEL_ID = "capture_channel"
        private const val NOTIF_ID = 1001
        private const val DETECT_INTERVAL_MS = 400L 
        private const val MATCH_THRESHOLD = 0.70 
        private const val HIT_COOLDOWN_MS = 3500L 

        fun start(context: Context, resultCode: Int, data: Intent) {
            val i = Intent(context, ScreenCaptureService::class.java).apply {
                putExtra("resultCode", resultCode)
                putExtra("data", data)
            }
            ContextCompat.startForegroundService(context, i)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ScreenCaptureService::class.java))
        }
    }

    private var projection: MediaProjection? = null
    private var vDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var worker: HandlerThread? = null
    private var handler: Handler? = null

    private var originalTemplate: Mat? = null
    private var lastCheckAt = 0L
    private var lastHitAt = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForegroundSafely()

        if (!OpenCVLoader.initLocal()) Log.e(TAG, "OpenCV init gagal")
        
        // BACA GAMBAR DARI GALERI HP (YANG DISIMPAN OLEH MainActivity)
        loadTemplateFromLocal()
        
        worker = HandlerThread("cap-worker").also { it.start() }
        handler = Handler(worker!!.looper)
    }

    private fun startForegroundSafely() {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Jarvish AKTIF")
            .setContentText("Mencari simbol centang...")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true).build()
            
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val resultCode = intent?.getIntExtra("resultCode", 0) ?: 0
        val data = intent?.getParcelableExtra<Intent>("data")
        if (data == null || projection != null) return START_NOT_STICKY
        startCapture(resultCode, data)
        return START_STICKY
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = mgr.getMediaProjection(resultCode, data)
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { cleanup() }
        }, handler)

        val dm = resources.displayMetrics
        reader = ImageReader.newInstance(dm.widthPixels, dm.heightPixels, PixelFormat.RGBA_8888, 2)
        vDisplay = projection?.createVirtualDisplay(
            "cap", dm.widthPixels, dm.heightPixels, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader!!.surface, null, handler
        )
        reader?.setOnImageAvailableListener({ r -> onFrame(r) }, handler)
    }

    private fun onFrame(r: ImageReader) {
        val now = System.currentTimeMillis()
        if (now - lastCheckAt < DETECT_INTERVAL_MS) {
            r.acquireLatestImage()?.close()
            return
        }
        lastCheckAt = now

        val image = r.acquireLatestImage() ?: return
        try {
            val bmp = image.toBitmap()
            image.close()
            detectWithMultiScale(bmp)
        } catch (e: Exception) {
            image.close()
        }
    }

    private fun detectWithMultiScale(bmp: Bitmap) {
        val tmpl = originalTemplate ?: return

        val screen = Mat()
        Utils.bitmapToMat(bmp, screen)
        Imgproc.cvtColor(screen, screen, Imgproc.COLOR_RGBA2GRAY)

        if (tmpl.cols() > screen.cols() || tmpl.rows() > screen.rows()) {
            screen.release()
            return
        }

        val result = Mat()
        val scales = doubleArrayOf(0.8, 0.9, 1.0, 1.1, 1.2) 

        for (scale in scales) {
            val resizedTmpl = Mat()
            Imgproc.resize(tmpl, resizedTmpl, Size(tmpl.cols() * scale, tmpl.rows() * scale))

            if (resizedTmpl.cols() > screen.cols() || resizedTmpl.rows() > screen.rows()) {
                resizedTmpl.release()
                continue
            }

            Imgproc.matchTemplate(screen, resizedTmpl, result, Imgproc.TM_CCOEFF_NORMED)
            val mmr = Core.minMaxLoc(result)

            if (mmr.maxVal >= MATCH_THRESHOLD) {
                val now = System.currentTimeMillis()
                if (now - lastHitAt > HIT_COOLDOWN_MS) {
                    lastHitAt = now
                    
                    val cx = (mmr.maxLoc.x + resizedTmpl.cols() / 2.0).toFloat()
                    val cy = (mmr.maxLoc.y + resizedTmpl.rows() / 2.0).toFloat()
                    
                    val intent = Intent(MLBBService.ACTION_CHECK_DETECTED).apply {
                        setPackage(packageName)
                        putExtra("x", cx)
                        putExtra("y", cy)
                    }
                    sendBroadcast(intent)
                    
                    resizedTmpl.release()
                    screen.release()
                    result.release()
                    return 
                }
            }
            resizedTmpl.release()
        }
        screen.release()
        result.release()
    }

    private fun loadTemplateFromLocal() {
        try {
            val f = File(filesDir, "my_template.png")
            if (f.exists()) {
                val bmp = BitmapFactory.decodeFile(f.absolutePath)
                if (bmp != null) {
                    val rgba = Mat()
                    Utils.bitmapToMat(bmp, rgba)
                    val gray = Mat()
                    Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
                    originalTemplate = gray
                    Log.d(TAG, "Template berhasil dimuat dari HP")
                }
            } else {
                Log.e(TAG, "Gambar template belum dipilih di aplikasi!")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gagal memuat template", e)
        }
    }

    private fun Image.toBitmap(): Bitmap {
        val plane = planes[0]
        val rowPadding = plane.rowStride - plane.pixelStride * width
        val bmp = Bitmap.createBitmap(
            width + rowPadding / plane.pixelStride, height, Bitmap.Config.ARGB_8888
        )
        bmp.copyPixelsFromBuffer(plane.buffer)
        val cropped = Bitmap.createBitmap(bmp, 0, 0, width, height)
        if (cropped !== bmp) bmp.recycle()
        return cropped
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Screen Capture", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun cleanup() {
        reader?.setOnImageAvailableListener(null, null)
        reader?.close(); reader = null
        vDisplay?.release(); vDisplay = null
        projection?.stop(); projection = null
        originalTemplate?.release(); originalTemplate = null
    }

    override fun onDestroy() {
        cleanup()
        worker?.quitSafely(); worker = null; handler = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
