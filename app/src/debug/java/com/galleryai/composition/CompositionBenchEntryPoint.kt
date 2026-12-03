package com.galleryai.composition

import com.galleryai.composition.engine.ComposeEngine
import com.galleryai.composition.perception.OrtSessionManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Debug-only Hilt EntryPoint for instrumentation tests running against the app SingletonComponent.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface CompositionBenchEntryPoint {
    fun composeEngine(): ComposeEngine
    fun ortSessionManager(): OrtSessionManager
}
