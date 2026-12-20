# 版本发布交互与电视遥控器适配设计

日期：2026-12-15

## 目标

1. Web 版本发布改为「新增版本」模态框：版本号、versionCode、纯文本多行更新日志、点击或拖拽 APK，保存。
2. Android 版本更新：打开设置页不弹窗；底部「检查更新」入口显示状态；点击后弹更新日志；点更新后显示下载进度条，下载完自动安装；已缓存且哈希一致直接安装；清理缓存时清空 apk_cache。
3. 修复 APK 下载「校验失败」根因。
4. 全面审查并补齐电视遥控器交互适配。

## 修复：APK 校验失败根因

后端 `AppLatest` 返回 `file_url="/api/asset/"+hash`（不含 `.apk`），而 APK 存储在 `assets/{hash前2位}/{hash}.apk`，且 APK 未写 assets 表，Download 查不到扩展名 → 打开 `{hash}` 无扩展名文件 404/500 → Android 把错误页当 APK 下载 → SHA 校验失败。

修复：
- `AppLatest` 返回 `file_url="/api/asset/"+hash+".apk"`。
- Android `download()` 校验 `resp.isSuccessful()`，非 200 直接报错。

## Web 版本发布

Versions.vue：
- 移除顶部平铺输入，改为「新增版本」按钮。
- 弹 el-dialog：版本号、版本码、更新日志(textarea)、拖拽/点击上传 APK(el-upload drag, auto-upload=false)。
- 提交 FormData: file/version_name/version_code/changelog，后端契约不变。
- 保存成功后关闭弹窗并刷新列表。

## Android 更新流程

SettingsActivity：
- 打开页 500ms 静默检查，不弹窗，只更新入口状态文案：
  - 默认「检查更新」；检查中「正在检查更新…」；有新版本「发现新版本，点击查看」；无更新「已是最新版本」。
- 点击入口：
  - 有新版本 → 弹更新日志弹窗。
  - 未知/无更新 → 现场检查；发现新版弹窗，否则 Toast「已是最新版本」。
- 更新弹窗改为自定义 TV Dialog：标题、版本号、可滚动日志(ScrollView + TextView)、更新/取消按钮，大焦点，上下左右与确认/返回支持。
- 点「更新」→ 弹窗内显示进度条，下载完成自动 install；若缓存 APK 哈希一致则直接 install。
- Updater 增加下载进度回调 onProgress(int percent)。

Updater：
- `file_url` 带 `.apk`；下载校验 HTTP 状态码。
- 下载进度通过 okhttp Response body stream 累计长度（无 Content-Length 时按已写字节，进度未知显示不确定态）。

缓存清理：
- CacheManager.clearAll 同时删除 `apk_cache` 目录内容；新增 Updater.clearCache(ctx)。

## 电视遥控器适配（本轮范围）

- SettingsActivity：
  - 后端地址输入框可遥控器聚焦，确认键进入编辑，编辑完成保存。
  - 所有按钮补 nextFocusUp/Down/Left/Right；btn_project、btn_retry_mqtt 补焦点；btn_retry_mqtt 动态隐藏前清焦点。
  - 覆盖 onBackPressed 返回上一焦点/退出。
- MainActivity：
  - onKeyDown DOWN 不再无条件抢焦点；栏显示时自动聚焦首个按钮，隐藏时清焦点。
  - onBackPressed：有播放内容先收起/显示控制栏，不直接退出；无内容再退出。
  - statusLayer 长文本包 ScrollView。
- Player WebView：KEYCODE_BACK 优先由 WebView 处理；非 WebView 时交回 MainActivity。

## 非目标

- 不引入富文本库；更新日志存纯文本。
- 不改后端版本上传 multipart 契约。
- 不实现多实例/多账号。

## 验收

1. Web 新增版本模态框可填版本号/码、多行日志、拖拽或点击上传、保存后列表出现。
2. Android 打开设置页不弹窗，入口状态文案正确；点击有新版弹日志；更新弹窗内下载进度+自动安装；缓存复用直接安装；清理缓存清空 apk_cache。
3. APK 下载不再「校验失败」。
4. 遥控器可完成设置页全部操作、更新弹窗导航、主界面控制栏显隐与返回。
