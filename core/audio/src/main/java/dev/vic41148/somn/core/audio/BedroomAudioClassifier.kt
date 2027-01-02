package dev.vic41148.somn.core.audio

import dev.vic41148.somn.core.domain.model.AudioEventType

/**
 * Abstraction for on-device bedroom audio classifiers (v0.2.9 Item 1.4).
 * Currently implemented by [YamnetAudioClassifier]; prepares a clean seam
 * for a future purpose-trained bedroom CNN (`BC-ResNet-3`) in v0.2.10.
 */
interface BedroomAudioClassifier : AutoCloseable {
    val droppedWindowCount: Int
    fun classifyDetailed(buffer: ShortArray): YamnetInferenceResult?
    fun classify(buffer: ShortArray): AudioEventType? = classifyDetailed(buffer)?.type
    override fun close()
}
