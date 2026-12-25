package com.blindnav.assist.feedback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.blindnav.assist.R
import vn.blindnav.core.AlertLevel
import vn.blindnav.core.AudioClip
import vn.blindnav.core.HazardAlert
import vn.blindnav.core.HazardType
import java.io.File
import java.util.Locale

/** Các mã clip 1 từ ≤ 300 ms nạp sẵn trong `SoundPool`. */
enum class SoundClipKey(val fileName: String, val rawResId: Int, val vietnameseWord: String) {
    STOP("clip_stop.wav", R.raw.clip_stop, "Dừng!"),
    LEFT("clip_left.wav", R.raw.clip_left, "Trái!"),
    RIGHT("clip_right.wav", R.raw.clip_right, "Phải!"),
    CAR("clip_car.wav", R.raw.clip_car, "Ô tô!"),
    MOTORBIKE("clip_motorbike.wav", R.raw.clip_motorbike, "Xe máy!"),
    STAIRS("clip_stairs.wav", R.raw.clip_stairs, "Cầu thang!"),
    POTHOLE("clip_pothole.wav", R.raw.clip_pothole, "Ổ gà!")
}

/**
 * Bộ chọn clip âm thanh thuần Kotlin từ [HazardAlert] (tách ra để Unit Test trên JVM).
 */
object AlertClipSelector {
    fun selectClip(alert: HazardAlert, classId: Int? = null): SoundClipKey? {
        if (alert.level == AlertLevel.FAIL_SAFE) return SoundClipKey.STOP
        if (alert.level == AlertLevel.CRITICAL) return SoundClipKey.STOP
        if (alert.audioClip == AudioClip.STOP && classId == 1) return SoundClipKey.MOTORBIKE
        if (alert.audioClip == AudioClip.STOP && classId == 2) return SoundClipKey.CAR
        if (alert.audioClip == AudioClip.STOP && classId == 5) return SoundClipKey.POTHOLE
        if (alert.audioClip == AudioClip.STOP && (classId == 6 || classId == 7)) return SoundClipKey.STAIRS
        return when (alert.audioClip) {
            AudioClip.STOP -> SoundClipKey.STOP
            AudioClip.LEFT -> SoundClipKey.LEFT
            AudioClip.RIGHT -> SoundClipKey.RIGHT
            AudioClip.NONE -> when (alert.hazardType) {
                HazardType.H2_DROP_OFF -> SoundClipKey.STAIRS
                HazardType.SYSTEM_FAULT -> SoundClipKey.STOP
                else -> null
            }
        }
    }
}

/**
 * Bộ phản hồi âm thanh không cần nhìn dùng `SoundPool` nạp sẵn clip ≤ 300 ms (TV3 - Final Sprint).
 *
 * Nguyên tắc bắt buộc:
 * - TUYỆT ĐỐI KHÔNG gọi TTS trong lúc phát cảnh báo khẩn cấp (đảm bảo Proximity ≤ 350 ms).
 * - Phát hiện kết nối tai nghe **Bluetooth A2DP** (trễ thêm 150–300 ms) để cảnh báo người dùng
 *   chuyển sang loa ngoài / tai nghe có dây / dẫn truyền xương.
 * - Hỗ trợ nút cấu hình 1 lần (offline setup) dùng TTS Android tổng hợp 6 file giọng Việt thật
 *   lưu sẵn tại `files/audio_clips/` rồi nạp vào `SoundPool` thay cho tín hiệu dự phòng trong `res/raw/`.
 */
class AudioFeedbackController(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val soundPool: SoundPool = SoundPool.Builder()
        .setMaxStreams(2)
        .setAudioAttributes(
            AudioAttributes.Builder()
                // Dùng USAGE_MEDIA để âm cảnh báo ăn theo âm lượng loa/tai nghe chính (không bị tắt ở kênh Trợ năng).
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        .build()

    private val soundIds = HashMap<SoundClipKey, Int>()


    @Volatile
    private var lastStreamId: Int = 0

    @Volatile
    private var usingSynthesizedVietnameseVoices: Boolean = false

    init {
        soundPool.setOnLoadCompleteListener { _, sampleId, status ->
            if (status != 0) Log.w(TAG, "SoundPool load failed: $sampleId status=$status")
        }
        preloadAllClips()
    }

    /** Nạp sẵn toàn bộ 7 clip vào `SoundPool` (ưu tiên file giọng Việt đã tổng hợp trên máy, fallback `res/raw/`). */
    @Synchronized
    fun preloadAllClips() {
        val customDir = getSynthesizedClipsDir()
        var customLoadedCount = 0

        SoundClipKey.entries.forEach { key ->
            val customFile = File(customDir, key.fileName)
            val id = if (customFile.isFile && customFile.length() > 100L) {
                customLoadedCount++
                soundPool.load(customFile.absolutePath, 1)
            } else {
                soundPool.load(appContext, key.rawResId, 1)
            }
            if (id != 0) soundIds.put(key, id)?.let { soundPool.unload(it) }
        }
        usingSynthesizedVietnameseVoices = customLoadedCount == SoundClipKey.entries.size
        Log.d(
            TAG,
            "[AUDIO] SoundPool preloaded ${soundIds.size} clips (vietnameseVoiceFiles=$usingSynthesizedVietnameseVoices)"
        )
    }

    /** Phát cảnh báo tức thời từ `SoundPool` (không bao giờ gọi TTS tại đây). */
    fun playAlert(alert: HazardAlert, interruptCurrent: Boolean = false, classId: Int? = null): Boolean {
        val key = AlertClipSelector.selectClip(alert, classId) ?: return false
        return playClip(key, interruptCurrent = interruptCurrent)
    }

    @Synchronized
    fun playClip(key: SoundClipKey, interruptCurrent: Boolean = false): Boolean {
        val sampleId = soundIds[key] ?: return false
        if (interruptCurrent && lastStreamId != 0) {
            soundPool.stop(lastStreamId)
        }
        val streamId = soundPool.play(sampleId, 1.0f, 1.0f, 1, 0, 1.0f)
        if (streamId != 0) {
            lastStreamId = streamId
            Log.d(TAG, "[AUDIO] SoundPool played ${key.name} ('${key.vietnameseWord}', interrupt=$interruptCurrent)")
            return true
        }
        Log.w(TAG, "SoundPool.play failed: streamId=0, clip=$key, sample=$sampleId")
        return false
    }

    /** Kiểm tra máy có đang phát âm thanh qua Bluetooth A2DP/BLE (gây trễ 150–300 ms) hay không. */
    fun isBluetoothAudioConnected(): Boolean {
        val mgr = audioManager ?: return false
        val outputs = mgr.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return outputs.any { dev ->
            dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
    }

    fun isUsingSynthesizedVietnameseVoices(): Boolean = usingSynthesizedVietnameseVoices

    fun getSynthesizedClipsDir(): File {
        val dir = File(appContext.filesDir, "audio_clips")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private val main = Handler(Looper.getMainLooper())
    private var synthesizer: TextToSpeech? = null

    fun synthesizeVietnameseClipsOnce(onFinished: (Boolean, String) -> Unit) {
        if (synthesizer != null) return
        val outDir = getSynthesizedClipsDir()
        val pending = SoundClipKey.entries.associateBy { it.name }.toMutableMap()
        var completed = 0

        fun finish() {
            main.removeCallbacksAndMessages(null)
            synthesizer?.shutdown()
            synthesizer = null
            if (completed > 0) preloadAllClips()
            onFinished(completed == SoundClipKey.entries.size,
                "Đã tạo $completed/${SoundClipKey.entries.size} clip. Kiểm tra gói giọng vi-VN nếu còn thiếu.")
        }

        fun record(id: String, success: Boolean) {
            main.post {
                if (synthesizer == null) return@post
                val key = pending.remove(id) ?: return@post
                val temp = File(outDir, key.fileName + ".tmp")
                if (success && temp.length() > 100 && temp.renameTo(File(outDir, key.fileName))) completed++
                if (pending.isEmpty()) finish()
            }
        }

        main.postDelayed({ finish() }, 30_000L)
        synthesizer = TextToSpeech(appContext) { status ->
            main.post {
                val tts = synthesizer ?: return@post
                if (status != TextToSpeech.SUCCESS || tts.setLanguage(Locale.forLanguageTag("vi-VN")) < 0) {
                    finish()
                    return@post
                }
                tts.setSpeechRate(1.35f)
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String) = Unit
                    override fun onDone(id: String) = record(id, true)
                    @Deprecated("Required by UtteranceProgressListener")
                    override fun onError(id: String) = record(id, false)
                })
                for (key in SoundClipKey.entries) {
                    val target = File(outDir, key.fileName + ".tmp")
                    val result = tts.synthesizeToFile(key.vietnameseWord, null, target, key.name)
                    if (result != TextToSpeech.SUCCESS) record(key.name, false)
                }
            }
        }
    }

    fun release() {
        main.removeCallbacksAndMessages(null)
        synthesizer?.shutdown()
        synthesizer = null
        try {
            soundPool.release()
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "BlindNavAudio"
    }
}
