# BiliFix

针对新版国际版（6.2.6）以上的版本实验性修复分支，详见[关于新版bilibili国际版的说明](https://github.com/xiaojiuwo233/BiliFix/issues/6)。

> 自用模块，不保证其稳定性，欢迎各位大佬贡献！

### 如果本模块对你有所帮助，欢迎点个[Star](https://github.com/xiaojiuwo233/BiliFix)，十分感谢！
### 请先阅读完整的[关于新版bilibili国际版的说明](https://github.com/xiaojiuwo233/BiliFix/issues/6)后再使用，此版本与旧版不兼容！

## 兼容性

- 支持哔哩哔哩国际版 `(com.bilibili.app.in)` 6.2.6 ~ 6.10.0 (理论可自动适配后续版本)
- Xposed API 101 或更高版本

## 功能

功能设置入口已集成进应用内设置

### 修复

- 恢复直播入口
- 完整竖屏模式入口
- 游戏中心入口
- 国内版搜索结果

### 增强

- 消息按钮移动到首页
- 显示IP属地
- 视频简介、评论与私信消息自由复制

## 已知问题

- 模块功能目前不完善，可能会出现闪退/功能无效等问题，请斟酌后使用

## 下载

- [稳定版 (带有**Pre-release**标志的版本)](https://github.com/xiaojiuwo233/BiliFix/releases)（推荐的CI，可能稳定）
- [CI](https://github.com/xiaojiuwo233/BiliFix/actions?query=branch%3A6.2.6)（包含最新的内容，可能不稳定）

## 反馈

如果你在使用过程中遇到问题，欢迎在[issue](https://github.com/xiaojiuwo233/BiliFix/issues/new)中提出。

注意，反馈前请先更新到最新[CI](https://github.com/xiaojiuwo233/BiliFix/actions?query=branch%3A6.2.6)后在设置中开启**详细日志**，并附上必要的复现步骤和日志，否则issue将会被关闭。

**此版本维护优先级较低，可能不会及时处理，反馈时请注明版本号**

## 致谢

本项目在开发过程中参考或使用了以下项目，向他们表示感谢！

- [BiliRoaming](https://github.com/yujincheng08/biliroaming)
- [PiliPlus](https://github.com/bggRGjQaUbCoE/PiliPlus)
- [DexKit](https://github.com/LuckyPray/DexKit)

## 许可证

本项目以 [GNU Affero General Public License v3.0](LICENSE) 开源。第三方组件仍遵循各自许可证。
