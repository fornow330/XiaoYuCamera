# 隐私说明 / Privacy Notice

小羽水印相机（包名 `cc.fornow.camera`）不收集、不上传、不分享任何个人信息。

## 本机保存的内容
- 拍摄的照片：写入系统相册 `Pictures/小羽水印相机/<项目简称>/`，只在本机。
- 应用设置（项目名、施工区域、栏目、水印样式、位置大小等）：存在本机 SharedPreferences 里。

## 联网做什么
1. **天气**：向 `api.open-meteo.com` 发一次按经纬度的请求，拿当前温度与天气代码，用于显示在水印上。请求只含经纬度，不含任何身份信息。
2. **检查更新**：向 GitHub Raw / jsDelivr / ghproxy 等 CDN 读取 `version.json`，对比版本号。不发送设备信息与使用行为。

定位权限只用于读取本机经纬度并写在水印上，不上传。

## 不做的事
- 无广告 SDK、无统计/埋点、无第三方追踪
- 无账号体系、无云同步、不上传照片
- 不读取通讯录、短信、通话记录

## 联系方式
开源仓库：https://github.com/fornow330/XiaoYuCamera
交流群：728403008

---

# Privacy Notice (English)

XiaoYu Watermark Camera (`cc.fornow.camera`) collects, uploads and shares no personal data.

Photos are saved to your own gallery under `Pictures/XiaoYuWatermarkCamera/<project>/`; settings live in the app's local SharedPreferences.

Network access is used only for (1) fetching current weather from `api.open-meteo.com` using the device coordinates, and (2) checking for updates by reading a public `version.json` from a CDN. No device identifiers or usage data are sent. Location is used solely to print coordinates on the watermark.

No ads, no analytics, no trackers, no accounts, no cloud upload of photos.
