# 飞流 fnStream TV 版

飞流 fnStream 的 Android TV 客户端（遥控操作、大屏海报墙）。NAS 上的
[fnStream](https://github.com/funwukong/fnStream) 继续作大脑：源、插件、采集、
竞速都在 NAS，电视只负责连接、浏览、搜索、详情、直播与播放。
空壳无内置片源、无内置订阅地址。

注意：只有飞牛上安装fnStream才能与飞流 fnStream TV 版配对，目前只支持局域网家庭电视使用，远程暂未测试！

## 1.0.0

- 首页：点播 / 直播 / 搜索 / 收藏 / 连接 / 设置六大按钮，最近观看大海报行
  （长按 OK 删除），顶部小 logo 与时钟。
- 点播：各媒体库 / 虚拟库胶囊切换、一屏两行海报墙、焦点记忆与海报预加载；
  详情左预览窗自动静音预览带网速，右标题规格站源年份，下简介 / 收藏 /
  换源 / 线路 / 选集一屏可见。
- 直播：设置里直接订阅（m3u / txt，多条增删启停、测试拉取）；进直播直接播
  上回频道、无记录播第一个、失败自动换台；左分类右频道半透明浮层背后播放；
  单击 OK 调直播地址列表（左分类右频道），GUIDE 键调节目单（EPG），上下换台、左右切线路、菜单键调底部菜单
  （配置 / 刷新 / 暂停 / EXO / 硬解 / 原始 / 音轨 / 视轨 / 源语种 / 反转 /
  跨类 / 换源），掉线重连。
- 播放：内置三引擎 EXO（Media3）/ IJK（ijkplayer FFmpeg 内核）/
  MPV（libmpv 内核），设置与播放菜单均可切换，直播与点播共用；
  硬件解码优先 / 自动 / 软解可切换、失败自动降级；
  卡顿自动换线、无首帧超时切换、安全模式降级解码；长按 OK 播放信息面板；
  选集 / 线路 / 倍速 / 字幕 / 音轨 / 跳片头片尾在进度条区菜单。
- 连接：服务端设备配对（管理台生成配对码，电视填 NAS 地址 + 配对码），
  多服务器与远端地址切换；自签 / 主机名不匹配证书弹信任确认并按主机 +
  指纹保存，不全放行。FN ID / fnos.net 门户暂不支持。
- 扫码填写：全部输入框可点开二维码，手机扫码或浏览器访问局域网临时地址
  填写（一次性、5 分钟过期、填完即关）。
- TMDB 元数据补全：Key 由用户在设置里填写（加密保存、可清除），包内不预填；
  成人条目不外查，成人库跟随服务端账号权限与福利开关。
- 启动直达上次页面，首屏优先、后台预热，设置页显示启动耗时。
- 最近观看与观看历史长按 OK 删除单条；观看历史页按菜单键一键清除
  （确认弹窗；尝试同步服务端历史并回查，无删除接口时本地隐藏并明示）。

未含：弹幕、离线下载、源池原生管理；
点播订阅链接目前只保存与测试拉取，导入走 fnStream 服务端。

## 构建

需要 JDK 17+ 与 Android SDK 35：

```bash
./gradlew :app:testTvDebugUnitTest :app:assembleTvRelease
```

正式包名 `app.fnstream.mobile.tv`（与 QA 并行包 `app.fnstream.mobile.tv.qa`
不同，装正式版需重新配对）；最低 Android 8.0（API 26），横屏 leanback。
正式签名只有一把固定钥匙，仓外保管、绝不入仓、绝不现生成；证书
SHA-256 `b5d6b5909b2620e7207d29813e8f9f952b06fbfc0cb721f1a9171bc0edf8ea63`，
与 1.0.0 正式版一致，后续正式包同签名覆盖升级。构建时经环境变量
`FNSTREAM_TV_KEYSTORE` / `FNSTREAM_TV_STORE_PASSWORD` /
`FNSTREAM_TV_KEY_ALIAS` / `FNSTREAM_TV_KEY_PASSWORD` 注入，或仓外属性文件
`FNSTREAM_TV_SIGNING_PROPERTIES`（默认 `~/.config/fnstream-tv/signing.properties`）。
CI 用 GitHub Secrets `FNSTREAM_TV_KEYSTORE_BASE64` 等四项注入。没配钥匙时
release 产出未签名包，不可用临时 debug 签名冒充正式包——临时签名包与
正式包签名不一致，用户装不上。`qa-debug.keystore` 只签并行 QA 包。

## 播放设置

设置页播放设置逐行：播放引擎（默认 MPV，可切 EXO/IJK）/ mpv.conf /
gpu-next（默认关）/ vulkan（默认关）/ 渲染方式 Surface /
缩放比例（原始/填充/拉伸）/ 长按倍速（默认 3 倍，长按 OK 倍速、
松开恢复）/ 后台播放（默认开）/ 预载设置（下一集预载）/
User-Agent / 解码模式。gpu-next、vulkan、mpv.conf 只对 MPV 生效。

订阅单入口：电视只一个扫码入口，微信扫码后手机页填订阅名称与
订阅地址两个框，发送即回传电视自动保存并测试。

收藏/历史：观看历史长按 OK 删除单条，菜单键一键清除历史
（确认弹窗）；服务端无历史删除接口时本地隐藏并明示未同步。

## 许可证与参考说明

本项目以 MIT 许可证发布（见 LICENSE），新代码干净重写。

- webhtv（GPL-3.0）、EasyTV（GPL-3.0）：只参考排版 / 焦点 / 播放引擎
  降级思路，未复制其代码。
- fnOSTV（MIT）：借鉴播放失败换线、安全模式、播放信息面板、直播浮层等
  思路，代码自行实现；证书信任坚持按主机 + 指纹确认，不采用全信任开关。
- AniBox（AGPL-3.0）/ iDuanJuTV（GPL-3.0）：未复制代码，仅借鉴飞牛影视
  接口的协议形态。
- IJK：GSYVideoPlayer 的 IJK Java 层（Apache-2.0）+
  arm64-v8a / armeabi-v7a 原生库（ijkplayer/FFmpeg，LGPL-2.1-or-later /
  GPL 组件以独立 .so 动态链接打包）；MPV：libmpv-android 封装（MIT）+
  libmpv/FFmpeg 原生库（LGPL-2.1-or-later / GPL 组件，独立 .so）。
  分发本 APK 时须保留上述组件的许可证与版权声明（见本节），
  并可应要求提供对应原生库的源代码获取方式（上游仓库：
  bilibili/ijkplayer、CarGuo/GSYVideoPlayer、
  jarnedemeulemeester/libmpv-android、mpv-player/mpv、FFmpeg/FFmpeg）。
  本应用自身代码仍为 MIT，与原生库动态链接。
- 依赖为 AndroidX / Media3 / OkHttp / Coil / ZXing 等宽松许可证组件。
- 包体积：三引擎双 ABI（arm64-v8a + armeabi-v7a，不含 x86）原生库
  使 APK 明显大于纯 EXO 版，Release 说明标注实际大小与 SHA256。
