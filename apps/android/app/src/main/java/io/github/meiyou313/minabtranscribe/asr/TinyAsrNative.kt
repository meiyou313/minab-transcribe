package io.github.meiyou313.minabtranscribe.asr

object TinyAsrNative {
    init {
        System.loadLibrary("minab_asr")
    }

    external fun nativeVersion(): Int

    external fun nativeLoadModel(
        asrBytes: ByteArray,
        vadBytes: ByteArray,
        paraBytes: ByteArray?,
        threads: Int
    ): Long

    external fun nativeFreeModel(modelHandle: Long)

    external fun nativeStartSession(modelHandle: Long, langs: String, beam: Int): Long

    external fun nativePushAudio(sessionHandle: Long, pcm16k: FloatArray): String

    external fun nativeFinishSession(sessionHandle: Long): String

    external fun nativeTranscribeFile(
        modelHandle: Long,
        pcm16k: FloatArray,
        langs: String,
        beam: Int
    ): String
}
