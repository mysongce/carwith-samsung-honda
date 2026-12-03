# HondaDash 第三方声明 / Third-party notices

- [CarNine](https://github.com/xiaolu5hao/CarNine-Ninebot)，提交 f97b9300d62a2737c098a58108057b3e25960b72。CarLife 会话和软件解码模块按 Apache-2.0 引入并适配。保留 [LICENSE](app/src/main/assets/licenses/CarNine-LICENSE.txt) 与 [NOTICE](app/src/main/assets/licenses/CarNine-NOTICE.txt)。
- [Ninebot Pro](https://github.com/xmz28/ninebot_pro) 是上游 CarWithin 的仪表输出实现来源；HondaDash 0.3.0 起只保留本田 PXC 通道，P2P 核验、九号封包、KCP 与台铃/极核传输代码均已删除，仅保留其视频编码思路。
- AndroidX、Compose 和 Material Icons 由 Gradle 声明并按各自的 Apache-2.0 许可分发。
# Samsung CarLife+ input

The source files under `app/src/main/java/io/github/shaonialife/carptocar/` were imported from [CarPToCarL-Samsung](https://github.com/HUSTer2013/CarPToCarL-Samsung/tree/eed474465f13f745b433b6fc11afa2c6881163b1). The Honda bridge adds a control disconnect callback, cancellation during startup and an explicit keyframe request. The MIT license and upstream notices are bundled under `app/src/main/assets/licenses/`.

