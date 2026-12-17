package com.blindnav.assist.feedback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import android.speech.tts.TextToSpeech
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
    MOTORBIKE("clip_motorbike.wav", R.raw.clip_motorbike, "Xe máy!"),
    STAIRS("clip_stairs.wav", R.raw.clip_stairs, "Cầu thang!"),
    POTHOLE("clip_pothole.wav", R.raw.clip_pothole, "Ổ gà!")
}

/**
 * Bộ chọn clip âm thanh thuần Kotlin từ [HazardAlert] (tách ra để Unit Test trên JVM).
 */
object AlertClipSelector {
    fun selectClip(alert: HazardAlert): SoundClipKey? {
        if (alert.level == AlertLevel.FAIL_SAFE) return SoundClipKey.STOP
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
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        .build()

    private val soundIds = HashMap<SoundClipKey, Int>()
    private val loadedIds = HashSet<Int>()

    @Volatile
    private var lastStreamId: Int = 0

    @Volatile
    private var usingSynthesizedVietnameseVoices: Boolean = false

    init {
        soundPool.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0) {
                synchronized(loadedIds) { loadedIds.add(sampleId) }
            }
        }
        preloadAllClips()
    }

    /** Nạp sẵn toàn bộ 6 clip vào `SoundPool` (ưu tiên file giọng Việt đã tổng hợp trên máy, fallback `res/raw/`). */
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
            soundIds[key] = id
        }
        usingSynthesizedVietnameseVoices = customLoadedCount == SoundClipKey.entries.size
        Log.d(
            TAG,
            "[AUDIO] SoundPool preloaded ${soundIds.size} clips (vietnameseVoiceFiles=$usingSynthesizedVietnameseVoices)"
        )
    }

    /** Phát cảnh báo tức thời từ `SoundPool` (không bao giờ gọi TTS tại đây). */
    fun playAlert(alert: HazardAlert, interruptCurrent: Boolean = false): Boolean {
        val key = AlertClipSelector.selectClip(alert) ?: return false
        return playClip(key, interruptCurrent = interruptCurrent)
    }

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

    /**
     * Tiện ích chạy 1 lần ngoài lúc dẫn đường (không chạy trong vòng lặp cảnh báo):
     * dùng Android TTS tiếng Việt tổng hợp 6 clip 1 từ thành file WAV rồi nạp lại vào `SoundPool`.
     */
    fun synthesizeVietnameseClipsOnce(onFinished: (Boolean, String) -> Unit) {
        val outDir = getSynthesizedClipsDir()
        var tts: TextToSpeech? = null
        tts = TextToSpeech(appContext) { status ->
            if (status != TextToSpeech.SUCCESS) {
                onFinished(false, "TTS không khả dụng trên máy — giữ nguyên 6 clip âm thanh dự phòng trong res/raw/.")
                return@TextToSpeech
            }
            val viRes = tts?.setLanguage(Locale.forLanguageTag("vi-VN"))
            if (viRes == TextToSpeech.LANG_MISSING_DATA || viRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.shutdown()
                onFinished(false, "Thiếu gói giọng vi-VN — giữ nguyên 6 clip âm thanh dự phòng trong res/raw/.")
                return@TextToSpeech
            }
            tts?.setSpeechRate(1.35f) // Đọc nhanh gọn ≤ 300 ms
            var okCount = 0
            SoundClipKey.entries.forEach { key ->
                val target = File(outDir, key.fileName)
                val r = tts?.synthesizeToFile(key.vietnameseWord, null, target, "gen_${key.name}")
                if (r == TextToSpeech.SUCCESS) okCount++
            }
            // Nạp lại sau khi TTS ghi file xong (khoảng 1.5s)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                preloadAllClips()
                try {
                    tts?.shutdown()
                } catch (_: Throwable) {
                }
                onFinished(
                    okCount == SoundClipKey.entries.size,
                    "Đã tổng hợp $okCount/${SoundClipKey.entries.size} clip tiếng Việt nạp vào SoundPool."
                )
            }, 1500L)
        }
    }

    fun release() {
        try {
            soundPool.release()
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "BlindNavAudio"
    }
}
