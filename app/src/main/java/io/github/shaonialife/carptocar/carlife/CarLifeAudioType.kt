package io.github.shaonialife.carptocar.carlife

internal fun carLifeAudioTypeName(type: Int): String =
    when (type) {
        CarLifeProtocol.MUSIC_PKG_INIT -> "INIT"
        CarLifeProtocol.MUSIC_PKG_STOP -> "停止"
        CarLifeProtocol.MUSIC_PKG_PAUSE -> "暂停"
        CarLifeProtocol.MUSIC_PKG_RESUME -> "恢复"
        CarLifeProtocol.MUSIC_PKG_NORMAL -> "PCM"
        CarLifeProtocol.TTS_PKG_INIT -> "TTS-INIT"
        CarLifeProtocol.TTS_PKG_STOP -> "TTS-停止"
        CarLifeProtocol.TTS_PKG_NORMAL -> "TTS-PCM"
        else -> "0x%X".format(type)
    }
