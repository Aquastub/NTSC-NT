package com.ntscandroid.app

import java.nio.ByteBuffer

class NtscrtNative {
    companion object {
        init { System.loadLibrary("ntscrt_android") }

        @JvmStatic external fun nativeCreate(shaderDirectory: String): Long
        @JvmStatic external fun nativeSetLook(handle: Long, lookJson: String): Boolean
        @JvmStatic external fun nativePrepareFrame(
            source: ByteBuffer,
            rowStride: Int,
            sourceWidth: Int,
            sourceHeight: Int,
            rotationDegrees: Int,
            frontLens: Boolean,
            output: ByteBuffer
        ): Boolean

        @JvmStatic external fun nativeProcess(
            handle: Long,
            source: ByteBuffer,
            rowStride: Int,
            sourceWidth: Int,
            sourceHeight: Int,
            rotationDegrees: Int,
            frontLens: Boolean,
            output: ByteBuffer,
            frameNumber: Long
        ): Boolean
        @JvmStatic external fun nativeProcessPrepared(
            handle: Long,
            source: ByteBuffer,
            sourceWidth: Int,
            sourceHeight: Int,
            output: ByteBuffer,
            frameNumber: Long,
            maxProcessingWidth: Int
        ): Boolean

        @JvmStatic external fun nativeDescribe(shaderDirectory: String): String
        @JvmStatic external fun nativeDestroy(handle: Long)
    }
}
