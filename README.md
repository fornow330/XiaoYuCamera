# 小羽水印相机 (XiaoYuCamera)

工地监理用的水印相机：拍照自动把工程留痕信息烧进照片（项目名 / 施工区域 / 检查问题 / 拍摄时间 / 天气 / 单位），也可以给相册里的照片补水印。完全离线，时间和地点取自系统与定位，不做可篡改的"外挂水印"。

- 包名：`cc.fornow.camera`
- 作者：fornow
- 交流群：728403008
- 开源协议：GNU GPL v3.0（见 `LICENSE`）

## 功能

- 工程卡片式水印：蓝条页眉 + Logo 框 + 行式信息 + 单位页脚，按图片宽度等比缩放
- 水印可拖动、四角缩放、双击进编辑页；透明度 30%–100%
- 栏目行可增删、长按排序、行内改名；内置施工区域、检查问题、拍摄时间、天气、经纬度
- 多套样式方案，可导出/导入文本
- 天气自动获取（open-meteo，30 分钟节流）；经纬度取最近一次定位（大致位置只印到三位小数）
- 连拍拼图：连续拍 3 张竖向拼成一张再统一烧印
- 环拍全景：连拍 8 张横向拼成一张「现场全貌」留痕照
- 过程记录：录一小段现场视频（上限 5 分钟），录像结束后自动加水印
- 视频加水印：给相册里的视频烧印水印，原音轨按视频首帧对齐搬过去（GL 备用路径兜底）
- 照片手写标注：圈画、换色、撤销，标注在水印之下
- 应用内相册：只看本机拍的水印照片，可看大图、删除、多选分享；按项目筛选并记住上次筛选
- 台账：每张照片落一条记录（拍摄时间/项目/单位/区域/内容/问题/地点/天气/校验码/签名），
  可修改、复制、分享、补录、按项目与范围筛选、导出 CSV（末尾附整册指纹）、清理已删照片
- 工作记录日报：按今天 / 昨天 / 近 7 天出一页 A4 表格（多了自动续页），页眉报「共 N 条 · 问题 M 条」
- 影像记录报告：按范围或手动挑最多 40 张，出一张照片一页的 A4 册子（封面 + 台账字段 + 校验码）
- 校验码与签名：照片上可印「画面尺寸 + 水印文字」的 SHA-256 前 4 字节；台账带本机 Keystore 签名，详情页可验签
- 栏目内容点一下即清空旧文（未输入就离开自动放回）；输入历史候选可一键复用上次内容
- 台账条目带坐标时可在地图上查看拍摄位置
- 多项目：切换项目、锁定/归档（锁定后快门与录像不出片，照片与台账照常可查）
- 横拍：取景框画面与水印横向铺满，界面文字原地旋转 90°
- 闪光灯三态（关 / 拍照闪一次 / 常亮）、前后摄切换、九宫格参考线
- 深色模式跟随系统；界面纯代码构建，无 layout XML
- 启动后台检查更新（GitHub 发布清单 + 飞书云盘兜底）

## 构建

需要 JDK 17 与 Android SDK（compileSdk 34、build-tools 34.0.0）：

```bash
JAVA_HOME=/path/to/jdk17 gradle assembleRelease
```

- 签名：把 `keystore/xxx.jks` 与 `signing.properties` 放在项目根目录，内容形如

```properties
storeFile=keystore/xxx.jks
storePassword=***
keyAlias=***
keyPassword=***
```

没有 `signing.properties` 时也能编译出未签名的 release 包，方便自己试。
**keystore 与 signing.properties 已加入 `.gitignore`，不会随仓库发布。**

## 目录

```
app/src/main/java/cc/fornow/camera/
  MainActivity.java      拍照页 / 加水印页 / 底部导航
  Watermark.java         水印卡片绘制（核心几何与排版）
  WmLayerView.java       水印拖动缩放手势层（支持横屏坐标系）
  WatermarkView.java     取景实时水印层
  PhotoPreviewView.java  加水印页照片预览
  DrawLayer.java         照片手写标注
  WatermarkEditPage.java 水印编辑页
  WmConfig.java          水印配置与栏目行
  WmStyleStore.java      样式方案存取
  GalleryActivity.java   应用内相册
  ImageSaver.java        保存到 MediaStore
  WeatherFetcher.java    天气与定位
  UpdateChecker.java     多源版本检查
```

## 许可

Copyright (C) 2026 fornow

本程序是自由软件：你可以再分发和/或修改它，但须遵守由自由软件基金会发布的 GNU 通用公共许可证第 3 版（或你选择的任何更新版本）的条款。

本程序基于"有用"的目的分发，但不提供任何担保，甚至不包括适销性或特定用途适用性的默示担保。详见 GNU 通用公共许可证。

简单说：可以自由使用、修改、分发，但如果基于它做出新程序并对外发布，必须同样以 GPL 开源，并保留版权声明。

## 隐私说明

本程序没有账号、没有服务器，也不采集任何使用统计。

- **定位**：只取系统最近一次定位做两件事——把经纬度写进水印的「经纬度」栏（只存在你手机上的照片里），以及向 open-meteo 查询当地天气。查询只发送经纬度，不携带设备号、账号或任何标识。
- **照片与视频**：全部在本机处理，只写入系统相册和「下载/小羽水印相机」目录，不上传到任何地方。
- **网络**：仅用于查询天气（open-meteo）和检查新版本（GitHub）。版本检查只拉 version.json。
- **数据备份**：已关闭系统自动备份（allowBackup=false），台账与配置不会随云备份外传。

天气数据来源：`Weather data by Open-Meteo.com`（CC BY 4.0）。

## 第三方组件

| 组件 | 许可 |
| --- | --- |
| AndroidX CameraX（camera-core / camera2 / lifecycle / view） | Apache License 2.0 |
| AndroidX Annotation / Lifecycle Runtime | Apache License 2.0 |
| open-meteo.com 天气接口 | CC BY 4.0（数据署名） |

Apache 2.0 与 GPLv3 兼容；本项目按 GPLv3 整体分发，未修改上述库源码。完整的 Apache 2.0 文本见 <https://www.apache.org/licenses/LICENSE-2.0>。
