package com.ntscandroid.app

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.ParcelFileDescriptor
import java.nio.ByteBuffer
import kotlin.concurrent.thread

/**
 * Records the *already processed* frames to MP4 (H.264 + optional AAC audio).
 *
 * Threading: start(), encodeFrame() and stop() must all be called from the SAME thread
 * (the analysis thread) because the EGL context is bound to it.
 */
class VideoRecorder(
    private val ctx: Context,
    private val width: Int,
    private val height: Int,
    private val withAudio: Boolean,
    private val frameRate: Int = 30,
    private val effects: () -> Triple<Boolean, Boolean, Float> = { Triple(false, false, 0f) },
) {
    // ---- output ----
    private lateinit var uri: Uri
    private lateinit var sink: Sink

    // ---- video ----
    private lateinit var vCodec: MediaCodec
    private var vTrack = -1
    private val vInfo = MediaCodec.BufferInfo()

    // ---- EGL / GL (draws the RGBA frame into the encoder's input surface) ----
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var glProgram = 0
    private var glTex = 0
    private var texReady = false

    // ---- audio ----
    private var aCodec: MediaCodec? = null
    private var aRecord: AudioRecord? = null
    private var aThread: Thread? = null
    @Volatile private var aRunning = false
    private var aTrack = -1

    private var t0Ns = 0L
    private var expectedTracks = 1
    private var audioOn = false

    fun matches(w: Int, h: Int) = (w and -2) == width && (h and -2) == height

    fun start() {
        val (u, pfd) = MediaSaver.newVideo(ctx)
        uri = u
        audioOn = withAudio && audioAvailable()
        expectedTracks = if (audioOn) 2 else 1
        sink = Sink(pfd, expectedTracks)

        // Video encoder fed through a Surface
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, (width * height * 10).coerceIn(2_000_000, 16_000_000))
            setInteger(MediaFormat.KEY_FRAME_RATE, frameRate.coerceIn(30, 60))
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        vCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        vCodec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val inputSurface = vCodec.createInputSurface()
        vCodec.start()
        initEgl(inputSurface)

        t0Ns = System.nanoTime()
        if (audioOn) startAudio()
    }

    /** [rgba] = tightly packed RGBA, width*height*4 bytes, top row first. */
    fun encodeFrame(rgba: ByteBuffer) {
        val ptsNs = System.nanoTime() - t0Ns
        GLES30.glViewport(0, 0, width, height)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, glTex)
        rgba.clear()
        if (!texReady) {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, rgba
            )
            texReady = true
        } else {
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D, 0, 0, 0, width, height,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, rgba
            )
        }
        GLES30.glUseProgram(glProgram)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(glProgram, "u_tex"), 0)
        val fx = effects()
        GLES30.glUniform1f(GLES30.glGetUniformLocation(glProgram, "u_night"), if (fx.first) 1f else 0f)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(glProgram, "u_fisheye"), if (fx.second) fx.third.coerceIn(0f, 0.35f) else 0f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsNs)
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
        drainVideo(false)
    }

    fun stop() {
        try {
            vCodec.signalEndOfInputStream()
            drainVideo(true)
        } catch (_: Exception) {
        }
        aRunning = false
        try { aThread?.join(2000) } catch (_: InterruptedException) {}
        try { vCodec.stop(); vCodec.release() } catch (_: Exception) {}
        releaseEgl()
        try { sink.stop() } catch (_: Exception) {}
        MediaSaver.finishVideo(ctx, uri)
    }

    // ------------------------------------------------------------------ video drain
    private fun drainVideo(endOfStream: Boolean) {
        val timeoutUs = if (endOfStream) 10_000L else 0L
        var idleSpins = 0
        while (true) {
            val idx = vCodec.dequeueOutputBuffer(vInfo, timeoutUs)
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream || ++idleSpins > 300) return
                }
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> vTrack = sink.addTrack(vCodec.outputFormat)
                idx >= 0 -> {
                    val data = vCodec.getOutputBuffer(idx)
                    if ((vInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) vInfo.size = 0
                    if (data != null && vInfo.size > 0 && vTrack >= 0) sink.write(vTrack, data, vInfo)
                    vCodec.releaseOutputBuffer(idx, false)
                    if ((vInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                }
            }
        }
    }

    // ------------------------------------------------------------------ EGL
    private fun initEgl(surface: android.view.Surface) {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)) { "eglInitialize failed" }
        val EGL_RECORDABLE_ANDROID = 0x3142
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        check(EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, num, 0) && num[0] > 0) {
            "No recordable EGL config"
        }
        eglContext = EGL14.eglCreateContext(
            eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0
        )
        eglSurface = EGL14.eglCreateWindowSurface(
            eglDisplay, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0
        )
        check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) { "eglMakeCurrent failed" }
        glProgram = GlUtil.program()
        glTex = GlUtil.createTexture()
    }

    private fun releaseEgl() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)
        }
        eglDisplay = EGL14.EGL_NO_DISPLAY
        eglContext = EGL14.EGL_NO_CONTEXT
        eglSurface = EGL14.EGL_NO_SURFACE
    }

    // ------------------------------------------------------------------ audio
    @Suppress("MissingPermission")
    private fun audioAvailable(): Boolean = try {
        val min = AudioRecord.getMinBufferSize(
            44100, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val probe = AudioRecord(
            MediaRecorder.AudioSource.MIC, 44100,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 2
        )
        val ok = probe.state == AudioRecord.STATE_INITIALIZED
        probe.release()
        ok
    } catch (_: Exception) { false }

    @Suppress("MissingPermission")
    private fun startAudio() {
        val sampleRate = 44100
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val rec = AudioRecord(
            MediaRecorder.AudioSource.MIC, sampleRate,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2
        )
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        aRecord = rec
        aCodec = codec
        aRunning = true
        rec.startRecording()

        aThread = thread(name = "ntsc-audio") {
            val info = MediaCodec.BufferInfo()
            val pcm = ByteArray(4096)
            var anchorUs = -1L
            var totalSamples = 0L
            var eosSent = false
            while (true) {
                if (!eosSent) {
                    val n = rec.read(pcm, 0, pcm.size)
                    if (n > 0) {
                        val samples = n / 2
                        if (anchorUs < 0) {
                            val nowUs = (System.nanoTime() - t0Ns) / 1000
                            anchorUs = (nowUs - samples * 1_000_000L / sampleRate).coerceAtLeast(0)
                        }
                        val ptsUs = anchorUs + totalSamples * 1_000_000L / sampleRate
                        totalSamples += samples
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            inBuf.clear()
                            inBuf.put(pcm, 0, n)
                            codec.queueInputBuffer(inIdx, 0, n, ptsUs, 0)
                        }
                    }
                    if (!aRunning) {
                        val inIdx = codec.dequeueInputBuffer(100_000)
                        if (inIdx >= 0) {
                            val ptsUs = anchorUs.coerceAtLeast(0) + totalSamples * 1_000_000L / sampleRate
                            codec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            eosSent = true
                        }
                    }
                }
                // drain
                var done = false
                while (true) {
                    val idx = codec.dequeueOutputBuffer(info, if (eosSent) 10_000 else 0)
                    if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        aTrack = sink.addTrack(codec.outputFormat)
                    } else if (idx >= 0) {
                        val data = codec.getOutputBuffer(idx)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0
                        if (data != null && info.size > 0 && aTrack >= 0) sink.write(aTrack, data, info)
                        codec.releaseOutputBuffer(idx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) { done = true; break }
                    }
                }
                if (done) break
            }
            try { rec.stop(); rec.release() } catch (_: Exception) {}
            try { codec.stop(); codec.release() } catch (_: Exception) {}
        }
    }

    // ------------------------------------------------------------------ muxer wrapper
    /** Starts the muxer once every expected track has been added; queues samples that arrive earlier. */
    private class Sink(private val pfd: ParcelFileDescriptor, private val expected: Int) {
        private val muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        private var added = 0
        private var started = false
        private class Pending(val track: Int, val data: ByteBuffer, val info: MediaCodec.BufferInfo)
        private val pending = ArrayList<Pending>()

        @Synchronized fun addTrack(format: MediaFormat): Int {
            val i = muxer.addTrack(format)
            added++
            if (added == expected) {
                muxer.start()
                started = true
                for (p in pending) muxer.writeSampleData(p.track, p.data, p.info)
                pending.clear()
            }
            return i
        }

        @Synchronized fun write(track: Int, data: ByteBuffer, info: MediaCodec.BufferInfo) {
            data.position(info.offset)
            data.limit(info.offset + info.size)
            if (started) {
                muxer.writeSampleData(track, data, info)
            } else {
                val copy = ByteBuffer.allocate(info.size)
                copy.put(data)
                copy.flip()
                val ci = MediaCodec.BufferInfo()
                ci.set(0, info.size, info.presentationTimeUs, info.flags)
                pending.add(Pending(track, copy, ci))
            }
        }

        @Synchronized fun stop() {
            try { if (started) muxer.stop() } finally {
                muxer.release()
                pfd.close()
            }
        }
    }
}
