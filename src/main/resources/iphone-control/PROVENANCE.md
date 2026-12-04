# 内置工具二进制来源（构建资源入库制，目录约定与 hdc 对齐）

| 路径 | 来源 | 版本 |
|------|------|------|
| iphone-control/mac-arm64/iphone-control | taxiao213/iphone-control Release v1.0.0 macos-arm64.tar.gz | v1.0.0 |
| iphone-control/mac-x64/iphone-control | 同上 macos-x86_64.tar.gz | v1.0.0 |
| iphone-control/linux-64/iphone-control | 同上 linux-x86_64.tar.gz | v1.0.0 |
| iphone-control/windows-x64/iphone-control-wind.exe | 同上 wind-windows-x64.zip（daemon，Windows 无 CLI） | v1.0.0 |
| go-ios/mac/ios | danielpaulus/go-ios v1.3.2 mac | v1.3.2 |
| go-ios/linux-64/ios | danielpaulus/go-ios v1.3.2 linux amd64 | v1.3.2 |
| go-ios/windows-x64/ios.exe | danielpaulus/go-ios v1.3.2 win | v1.3.2 |

SHA256 记录于本表旁列或提交说明；更新流程：取 fork 新 Release 对应资产 → 替换 → 改本表 → 提交。
CI 不联网拉取（build.yml 仅存在性校验）。
注意：fork v1.0.0 资产的 `--version` 字符串仍显示 0.3.4（Cargo.toml 版本未随 tag 升），功能为含
Windows 移植补丁的 v1.0.0 构建。
