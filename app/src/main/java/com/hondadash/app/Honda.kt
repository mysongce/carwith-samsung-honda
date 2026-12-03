package com.hondadash.app

/**
 * 唯一的仪表配置：本田。
 *
 * 换车型（或换不同尺寸的车机）只需要改 [StreamProfile.honda] 的默认参数；
 * 实际出画后仪表协商出的尺寸会被自动学习覆盖，见 [LearnedSizes]。
 */
internal object HondaProfile {
    const val TITLE = "本田"
    val profile: StreamProfile get() = StreamProfile.honda()
}
