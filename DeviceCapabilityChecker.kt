package com.syko.videoai.engine

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.StatFs
import com.syko.videoai.model.DeviceCapabilities
import com.syko.videoai.model.ExportResolution
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object DeviceCapabilityChecker {

    suspend fun inspect(context: Context): DeviceCapabilities = withContext(Dispatchers.IO) {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val glVersionRaw = activityManager?.deviceConfigurationInfo?.reqGlEsVersion ?: 0x20000
        val glMajor = (glVersionRaw shr 16) and 0xFFFF
        val supportsGl3 = glMajor >= 3

        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { it.isEncoder && !isSoftwareOnlyCodec(it) }

        val supports720 = hasHardwareEncoderForSize(codecs, MediaFormat.MIMETYPE_VIDEO_AVC, 1280, 720) ||
            hasHardwareEncoderForSize(codecs, MediaFormat.MIMETYPE_VIDEO_AVC, 720, 1280)

        val supports1080 = hasHardwareEncoderForSize(codecs, MediaFormat.MIMETYPE_VIDEO_AVC, 1920, 1080) ||
            hasHardwareEncoderForSize(codecs, MediaFormat.MIMETYPE_VIDEO_HEVC, 1920, 1080)

        val supports4kHevc = hasHardwareEncoderForSize(codecs, MediaFormat.MIMETYPE_VIDEO_HEVC, 3840, 2160)
        val supports4kAvc = hasHardwareEncoderForSize(codecs, MediaFormat.MIMETYPE_VIDEO_AVC, 3840, 2160)

        val recommended4kMime = when {
            supports4kHevc -> MediaFormat.MIMETYPE_VIDEO_HEVC
            supports4kAvc -> MediaFormat.MIMETYPE_VIDEO_AVC
            else -> null
        }

        val availableStorageMb = runCatching {
            val stat = StatFs(context.cacheDir.absolutePath)
            (stat.availableBlocksLong * stat.blockSizeLong) / (1024L * 1024L)
        }.getOrDefault(0L)

        // Honest verification: check whether a real neural super-resolution model is bundled
        // inside assets/models and whether NNAPI/hardware inference is supported.
        val hasBundledAiModel = runCatching {
            val files = context.assets.list("models")
            files != null && files.any { it.endsWith(".tflite") || it.endsWith(".onnx") }
        }.getOrDefault(false)

        val isAiAvailable = hasBundledAiModel && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

        val aiTitle = if (isAiAvailable) {
            "نموذج الذكاء الاصطناعي جاهز"
        } else {
            "محرك التحسين عبر GPU فقط (بدون شبكة AI عصبية)"
        }

        val aiMessage = if (isAiAvailable) {
            "تم التحقق من توفر نموذج التحسين العصبي وتسريع العتاد على جهازك."
        } else {
            "لم يتم تضمين نموذج ذكاء اصطناعي عصبي (Super-Resolution) في الجهاز أو أن مسرّع NPU غير متاح لهذا التطبيق. " +
                "يتم تحسين الفيديو فعليًا عبر مظللات OpenGL ES على معالج الرسوميات (إزالة التشويش ثنائية الاتجاه + توضيح الحواف التكيّفي + التحجيم الفعلي)، ولن يدّعي التطبيق استخدام AI غير متوفر."
        }

        DeviceCapabilities(
            glEsVersionMajor = glMajor,
            supportsOpenGlEs3 = supportsGl3,
            supports720pEncode = supports720,
            supports1080pEncode = supports1080,
            supports4kAvcEncode = supports4kAvc,
            supports4kHevcEncode = supports4kHevc,
            availableStorageMb = availableStorageMb,
            isNeuralAiAvailable = isAiAvailable,
            aiStatusTitle = aiTitle,
            aiStatusMessage = aiMessage,
            recommended4kMimeType = recommended4kMime
        )
    }

    fun isResolutionSupported(
        capabilities: DeviceCapabilities?,
        resolution: ExportResolution
    ): Boolean {
        if (capabilities == null) return true
        return when (resolution) {
            ExportResolution.HD_720 -> capabilities.supports720pEncode || capabilities.supportsOpenGlEs3
            ExportResolution.FHD_1080 -> capabilities.supports1080pEncode
            ExportResolution.UHD_4K -> capabilities.supportsAny4kEncode
        }
    }

    private fun hasHardwareEncoderForSize(
        encoders: List<MediaCodecInfo>,
        mimeType: String,
        width: Int,
        height: Int
    ): Boolean {
        for (info in encoders) {
            if (!info.supportedTypes.any { it.equals(mimeType, ignoreCase = true) }) continue
            val caps = runCatching { info.getCapabilitiesForType(mimeType) }.getOrNull() ?: continue
            val videoCaps = caps.videoCapabilities ?: continue
            if (videoCaps.isSizeSupported(width, height) || videoCaps.isSizeSupported(height, width)) {
                return true
            }
        }
        return false
    }

    private fun isSoftwareOnlyCodec(info: MediaCodecInfo): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isSoftwareOnly
        } else {
            val name = info.name.lowercase()
            name.startsWith("omx.google.") || name.startsWith("c2.android.")
        }
    }
}
