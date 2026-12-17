# AngelaClash

[English](README.md)

AngelaClash 是 Angela 家族里的概念车 Android 客户端，在本仓库原地换新装：
历史、包名（`io.chainbox.clash`）、签名身份与 GPL-3.0 义务保留；
界面、架构与内核通路全新。

- **界面**：方向 C「航线」——只做深色，十二生肖深色主题（克制温和、
  模块悬浮），默认猴 · 橄榄。底栏：首页 / 代理 / 订阅 / 设置。
- **内核**：mihomo 行为兼容。规则匹配模块以 Rust 重写
  （[angelaclash-core](https://github.com/dukangalex/angelaclash-core)），
  经 FFI 旁路嵌入，带开关，加载失败整集回退 Go 引擎。
- **转换**：订阅转换与托管脚本在 App 内本地运行，订阅原文不出设备。
- **基线**：IPv6/IPv4 双栈配置、国内直连国外代理、真链式入口到出口。

## 状态

第一阶段：可装机客户端骨架、五屏界面、本地订阅导入与转换、TUN 通路、
App 内规则匹配差分自检。Go 核心 JNI 打包为下一阶段。

## 原则

隐私优先、无遥测、订阅数据只存本机、日志导出前脱敏。六条地基同级：
隐私最大化、数据安全、高效节能、运行平稳、能力显式、开箱即用。

## 许可证

GPL-3.0，见 [LICENSE](LICENSE) 与 [NOTICE](NOTICE)。
