package com.galleryai.film

import com.galleryai.hncs.HncsRaw

/** Safe gate for C++ NDK film pixel loops; falls back to pure Kotlin on JVM unit tests. */
internal object FilmNative {
    val available: Boolean = try {
        HncsRaw.nativePing() == 1
    } catch (_: Throwable) {
        false
    }
}
