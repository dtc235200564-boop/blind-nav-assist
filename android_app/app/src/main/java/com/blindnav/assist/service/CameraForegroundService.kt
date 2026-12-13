package com.blindnav.assist.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.blindnav.assist.camera.CameraStatus
import com.blindnav.assist.camera.CameraTelemetry
import com.blindnav.assist.camera.CameraXController
import com.blindnav.assist.sensor.ImuSensorController
import com.blindnav.assist.ui.MainActivity
import java.util.Locale

/**
 * Foreground Service chuyên dụng duy trì CameraX `ImageAnalysis` khi điện thoại nằm trong túi đeo
 * hoặc chuyển xuống nền (TV3 - Ngày 3 / Thứ 4).
 *
 * Lưu ý tuân thủ chính sách Android 14+ (API 34+):
 * - Khai báo `android:foregroundServiceType="camera"` trong AndroidManifest.xml.
 * - Phải được khởi chạy từ lúc ứng dụng đang ở foreground (từ `MainActivity`) sau khi có quyền `CAMERA`.
 * - Gắn vòng đời CameraX trực tiếp vào [LifecycleService] nên khi `MainActivity` vào `onStop()`,
 *   luồng thu hình 30 FPS vẫn chạy liên tục ở nền và ghi log `[FGS_CAMERA]` kiểm chứng.
 */
class CameraForegroundService : LifecycleService() {

    private var cameraXController: CameraXController? = null
    private var imuSensorController: ImuSensorController? = null
    private var lastHeartbeatLogNs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)

        when (intent?.action) {
            ACTION_STOP -> {
                Log.d(TAG, "[FGS_CAMERA] Nhận lệnh dừng Foreground Service")
                stopServiceCleanly()
                return START_NOT_STICKY
            }

            else -> {
                startCameraForeground()
                return START_STICKY
            }
        }
    }

    private fun startCameraForeground() {
        val hasCameraPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasCameraPerm) {
            val msg = "Thiếu quyền CAMERA — không thể khởi chạy CameraForegroundService."
            Log.e(TAG, "[FGS_CAMERA] $msg")
            AppPipelineSession.updateFgsStatus { it.copy(isRunning = false, lastError = msg) }
            stopSelf()
            return
        }

        try {
            val notification = buildNotification("Đang thu hình CameraX 1x (chế độ MOCK)")
            val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
        } catch (ex: Exception) {
            val msg = "Không thể gọi startForeground(camera): ${ex.message}"
            Log.e(TAG, "[FGS_CAMERA] $msg", ex)
            AppPipelineSession.updateFgsStatus { it.copy(isRunning = false, lastError = msg) }
            stopSelf()
            return
        }

        if (cameraXController != null) {
            Log.d(TAG, "[FGS_CAMERA] Service đã chạy sẵn — bỏ qua khởi tạo trùng")
            return
        }

        AppPipelineSession.updateFgsStatus {
            it.copy(
                isRunning = true,
                totalFgsFrames = 0L,
                backgroundFrames = 0L,
                lastError = null
            )
        }
        AppPipelineSession.pipelineCoordinator.startCameraXMode()

        val controller = CameraXController(
            context = this,
            clock = AppPipelineSession.clock,
            onFrameReady = { imageMeta, timestampNs, telemetry ->
                AppPipelineSession.pipelineCoordinator.processCameraFrame(imageMeta, timestampNs)
                AppPipelineSession.updateCameraTelemetry(telemetry)
                handleFrameHeartbeat(timestampNs, telemetry)
            },
            onStatusChanged = { telemetry ->
                AppPipelineSession.updateCameraTelemetry(telemetry)
                if (telemetry.status == CameraStatus.ERROR) {
                    AppPipelineSession.updateFgsStatus { it.copy(lastError = telemetry.errorMessage) }
                }
            }
        )
        cameraXController = controller

        controller.start(
            lifecycleOwner = this,
            previewView = AppPipelineSession.getAttachedPreview(),
            resetMetrics = true
        )

        // Khởi chạy IMU + Gait LPF chạy đồng thời trong Foreground Service để FramePacket luôn có góc thật.
        val imu = ImuSensorController(
            context = this,
            clock = AppPipelineSession.clock,
            onImuUpdated = { imuTelemetry ->
                AppPipelineSession.updateImuTelemetry(imuTelemetry)
            }
        )
        imu.start()
        imuSensorController = imu

        // Cho phép MainActivity gắn/tháo PreviewView về sau mà không dừng ImageAnalysis của Service.
        AppPipelineSession.registerServicePreviewHandler { previewView ->
            controller.updatePreview(previewView)
        }
        Log.d(TAG, "[FGS_CAMERA] Started CameraForegroundService (type=camera + IMU Gait LPF)")
    }

    private fun handleFrameHeartbeat(timestampNs: Long, telemetry: CameraTelemetry) {
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val screenInteractive = powerManager?.isInteractive ?: true

        var totalFrames = 0L
        var bgFrames = 0L
        var isUiFg = true
        AppPipelineSession.updateFgsStatus { current ->
            val nextTotal = current.totalFgsFrames + 1L
            val nextBg = if (!current.isUiForeground || !screenInteractive) {
                current.backgroundFrames + 1L
            } else {
                current.backgroundFrames
            }
            totalFrames = nextTotal
            bgFrames = nextBg
            isUiFg = current.isUiForeground
            current.copy(
                isRunning = true,
                screenInteractive = screenInteractive,
                totalFgsFrames = nextTotal,
                backgroundFrames = nextBg,
                lastHeartbeatNs = timestampNs
            )
        }

        if (lastHeartbeatLogNs == 0L || timestampNs - lastHeartbeatLogNs >= HEARTBEAT_INTERVAL_NS) {
            lastHeartbeatLogNs = timestampNs
            val imu = AppPipelineSession.latestImuTelemetry
            Log.d(
                TAG,
                String.format(
                    Locale.US,
                    "[FGS_CAMERA] alive=true | uiForeground=%s | screenOn=%s | totalFrames=%d | bgFrames=%d | fps=%.1f | imuPitch=%.2f° | imuRoll=%.2f° | tsNs=%d",
                    isUiFg,
                    screenInteractive,
                    totalFrames,
                    bgFrames,
                    telemetry.fps,
                    imu.filteredPitchDeg,
                    imu.filteredRollDeg,
                    timestampNs
                )
            )
        }
    }

    private fun stopServiceCleanly() {
        AppPipelineSession.registerServicePreviewHandler(null)
        imuSensorController?.stop()
        imuSensorController = null
        cameraXController?.release()
        cameraXController = null
        AppPipelineSession.pipelineCoordinator.pause()
        AppPipelineSession.updateFgsStatus { it.copy(isRunning = false) }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        AppPipelineSession.registerServicePreviewHandler(null)
        imuSensorController?.stop()
        imuSensorController = null
        cameraXController?.release()
        cameraXController = null
        AppPipelineSession.updateFgsStatus { it.copy(isRunning = false) }
        Log.d(TAG, "[FGS_CAMERA] CameraForegroundService destroyed")
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "BlindNav Camera Foreground Service",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Duy trì thu hình CameraX khi thiết bị nằm trong túi đeo ngực."
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, CameraForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("BlindNav Assist — CameraX đang chạy nền (MOCK)")
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_media_pause, "Dừng", stopPending)
            .build()
    }

    companion object {
        private const val TAG = "BlindNavFgsCamera"
        private const val CHANNEL_ID = "blindnav_camera_fgs"
        private const val NOTIFICATION_ID = 1001
        private const val HEARTBEAT_INTERVAL_NS = 1_000_000_000L // Log heartbeat mỗi ~1 giây

        const val ACTION_START = "com.blindnav.assist.action.START_CAMERA_FGS"
        const val ACTION_STOP = "com.blindnav.assist.action.STOP_CAMERA_FGS"

        fun start(context: Context) {
            val intent = Intent(context, CameraForegroundService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, CameraForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
