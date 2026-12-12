package com.ntscandroid.app

import java.nio.ByteBuffer

/** Thin JNI wrapper around the Rust crate in /native (ntsc-rs core). */
object NtscNative {
    init { System.loadLibrary("ntsc_jni") }

    @JvmStatic external fun create(): Long
    @JvmStatic external fun destroy(handle: Long)

    /** id: see Params in MainActivity / set_param() in lib.rs. value 0..1 (id 10 = raw 0..3). */
    @JvmStatic external fun setParam(handle: Long, id: Int, value: Float)

    /** Load a preset JSON exported from the desktop ntsc-rs app. */
    @JvmStatic external fun loadPresetJson(handle: Long, json: String): Boolean

    /**
     * Rotate (clockwise [rotation] degrees), optionally mirror, then apply the NTSC/VHS effect.
     * [src]/[dst] must be direct ByteBuffers (RGBA8888). [dst] needs w*h*4 bytes.
     * Output size = (w,h) for rotation 0/180, (h,w) for 90/270.
     */
    @JvmStatic external fun process(
        handle: Long, src: ByteBuffer, srcStride: Int, w: Int, h: Int,
        rotation: Int, mirror: Boolean, dst: ByteBuffer
    ): Boolean
}
