package com.lzz.movsub.speech

class WhisperNative {
    external fun loadModel(modelPath: String): Boolean
    external fun releaseModel()
    external fun isAvailable(): Boolean
    external fun transcribe(samples: ShortArray, sampleRate: Int): String

    companion object {
        init {
            System.loadLibrary("movsub_whisper")
        }
    }
}
