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
- 天气自动获取（open-meteo，30 分钟节流）；经纬度取最近一次定位
- 连拍拼图：连续拍 3 张竖向拼成一张再统一烧印
- 照片手写标注：圈画、换色、撤销，标注在水印之下
- 应用内相册：只看本机拍的水印照片，可看大图、删除
- 横拍：取景框画面与水印横向铺满，界面文字原地旋转 90°
- 闪光灯三态（关 / 拍照闪一次 / 常亮）、前后摄切换、九宫格参考线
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
