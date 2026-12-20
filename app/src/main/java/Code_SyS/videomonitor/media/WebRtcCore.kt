package Code_SyS.videomonitor.media

import android.content.Context
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.PeerConnectionFactory
import org.webrtc.audio.JavaAudioDeviceModule

/** Общие ресурсы WebRTC для одной медиа-сессии. */
class WebRtcResources(
    val factory: PeerConnectionFactory,
    val eglBase: EglBase,
    val audioModule: JavaAudioDeviceModule
) {
    fun dispose() {
        runCatching { factory.dispose() }
        runCatching { audioModule.release() }
        runCatching { eglBase.release() }
    }
}

object WebRtcCore {
    @Volatile
    private var initialized = false

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (!initialized) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                        .setEnableInternalTracer(false)
                        .createInitializationOptions()
                )
                initialized = true
            }
        }
    }

    /**
     * @param sharedEglContext если задан, EGL-контекст ресурсов создаётся в группе
     * sharing с этим контекстом (нужно, чтобы рендерер предпросмотра мог рисовать
     * OES-кадры камеры).
     */
    fun createResources(
        context: Context,
        sharedEglContext: EglBase.Context? = null
    ): WebRtcResources {
        ensureInitialized(context)
        val app = context.applicationContext
        val eglBase = EglBase.create(sharedEglContext, EglBase.CONFIG_PLAIN)
        val adm = JavaAudioDeviceModule.builder(app)
            .setUseHardwareAcousticEchoCanceler(
                JavaAudioDeviceModule.isBuiltInAcousticEchoCancelerSupported()
            )
            .setUseHardwareNoiseSuppressor(
                JavaAudioDeviceModule.isBuiltInNoiseSuppressorSupported()
            )
            .createAudioDeviceModule()
        val factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(adm)
            .setVideoEncoderFactory(
                DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true)
            )
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
        return WebRtcResources(factory, eglBase, adm)
    }
}
