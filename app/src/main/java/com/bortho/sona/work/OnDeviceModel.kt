package com.bortho.sona.work

/** The on-device separation model (downloaded once, ~55 MB). */
interface OnDeviceModel {
    fun isReady(): Boolean
    suspend fun download(onProgress: (Float) -> Unit)
}
