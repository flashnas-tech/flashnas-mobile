# Material Symbols for Android

[简体中文](#zh-hans)

Android uses Google Material Symbols Rounded. iOS uses SF Symbols. Keep the approved symbol for each action. Do not draw or trace icons, edit their paths, or substitute a similar icon with a different meaning.

These Android vector drawables were converted directly from the Google assets saved under `docs/mobile-client-app/prototype/assets/icons/android/*.svg`. The adjacent `mapping.json` defines the resource names. Each `pathData` matches the original SVG. The only coordinate change is a translation from the SVG viewport `0 -960 960 960` to Android’s positive coordinates. The display size remains 24 dp. Directional arrows use `autoMirrored`. No custom icon library is needed.

| Android resource suffix | Material Symbol |
| --- | --- |
| scan | qr_code_scanner |
| lock | lock |
| wifi | wifi |
| computer | desktop_windows |
| chevron | chevron_right |
| files | folder |
| photos | photo_library |
| mine | account_circle |
| info | info |

The icons come from [Google Material Symbols](https://github.com/google/material-design-icons/tree/master/symbols/web). The app includes the [Apache License 2.0](src/main/res/raw/material_symbols_license.txt).

Use these assets for Add computer, bottom and side navigation, and the icons mapped in the prototype for the Files and Albums headers, backup settings, and media previews. For icons without a mapping, such as error placeholders, keep using AndroidX Material Icons. Do not draw custom paths.

---

<a id="zh-hans"></a>

# Android 官方图标资源

Android 使用 Google Material Symbols Rounded；iOS 使用 SF Symbols。不得手绘、描摹、修改路径或以相似图标替换已确认的语义。

本批 VectorDrawable 直接转换自 `docs/mobile-client-app/prototype/assets/icons/android/*.svg` 中已保存的官方资源，名称映射来自同级 `mapping.json`。所有 pathData 与原 SVG 一致；只将 SVG 的 `0 -960 960 960` 视口平移到 Android 的正坐标视口，显示尺寸仍为 24dp。方向箭头启用 autoMirrored。不引入自定义图标库。

| Android 资源后缀 | 官方 Material Symbol |
| --- | --- |
| scan | qr_code_scanner |
| lock | lock |
| wifi | wifi |
| computer | desktop_windows |
| chevron | chevron_right |
| files | folder |
| photos | photo_library |
| mine | account_circle |
| info | info |

来源：https://github.com/google/material-design-icons/tree/master/symbols/web 。Apache 2.0 正文随包保存于 `src/main/res/raw/material_symbols_license.txt`。添加电脑、底部/侧边导航，以及文件/相册顶部、备份设置和媒体预览中有原型映射的图标使用这些官方资源。异常占位等原型未映射图标仍使用 AndroidX 官方 Material Icons；不自绘路径。
