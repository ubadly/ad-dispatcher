# web-admin — Vue3 + Element Plus 管理后台

广告播控平台管理后台。技术栈：Vue 3 / Vite 5 / Element Plus / Pinia / Vue Router / Axios。

## 目录结构

```
web-admin/
├── index.html
├── vite.config.js          # dev 代理 /api -> localhost:8080
├── package.json
└── src/
    ├── main.js
    ├── App.vue
    ├── utils/http.js        # axios 封装：JWT 注入、统一 code/401 处理
    ├── router/index.js      # 路由 + 登录守卫
    ├── stores/auth.js       # 登录态
    ├── layout/Layout.vue    # 侧边栏 + 顶栏布局
    └── views/
        ├── Login.vue        # 登录
        ├── Devices.vue      # 设备管理（审核/禁用/远程指令）
        ├── Groups.vue       # 分组管理
        ├── Assets.vue       # 素材管理（上传/预览/删除）
        ├── Plans.vue        # 策略编辑器（拖拽排序、素材参数）
        ├── Config.vue       # 系统配置（MQTT/缓存/其他/改密）
        ├── Versions.vue     # APK 版本管理
        └── Logs.vue         # 业务日志查询/导出
```

## 运行

```bash
npm install
npm run dev      # http://localhost:5173，/api 代理到后端 :8080
npm run build    # 产出 dist/，由 nginx 托管
```

默认管理员账号 `admin`，密码由后端 `DEFAULT_PASSWORD`（默认 `admin123`）决定。

## 说明

- **登录鉴权**：JWT，存 `localStorage.token`，请求头 `Authorization: Bearer <token>`。
- **统一返回**：拦截器处理 `{code,msg,data,trace_id}`，`code!==200` 时弹错误提示，401 时跳登录。
- **策略编辑**：素材队列用上下移动按钮排序，图片/视频/网页各自参数（停留时长、音量/静音/循环、刷新间隔）在弹窗内配置。
