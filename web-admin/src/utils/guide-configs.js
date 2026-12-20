/**
 * 各页面的引导步骤配置。
 * element 用 CSS 选择器定位页面元素；每个页面需要给关键元素加稳定的 id 或 class。
 * 若元素不存在，driver.js 会跳过该步骤（不报错）。
 */
export const guideConfigs = {
  // 设备管理
  devices: [
    { element: '.el-tabs', popover: { title: '设备管理', description: '这里管理所有设备：已管理、待审核、已禁用三个标签页切换查看。' } },
    { element: '.toolbar .el-button', popover: { title: '刷新状态', description: '点击「刷新状态」会向所有在线设备下发查询指令，获取最新状态。' } },
    { element: '.el-table', popover: { title: '设备列表', description: '查看设备 SN、名称、在线状态、IP、存储、系统版本等信息。' } },
    { element: '.el-table__row .el-button', popover: { title: '操作按钮', description: '可查看详情、编辑、审核通过、禁用、下发指令、移出设备。' } }
  ],

  // 分组管理
  groups: [
    { element: '.el-card .el-input', popover: { title: '新建分组', description: '输入分组名称后点击「新建分组」，用于给设备分类。' } },
    { element: '.el-table', popover: { title: '分组列表', description: '查看所有分组，可删除分组（组内设备会变为无分组）。' } }
  ],

  // 素材管理
  assets: [
    { element: '.el-input', popover: { title: '搜索素材', description: '按名称关键词搜索素材，右侧下拉可按类型筛选。' } },
    { element: '.el-upload', popover: { title: '上传素材', description: '上传图片或视频，支持批量上传，每个文件显示独立进度条。' } },
    { element: '.el-table', popover: { title: '素材列表', description: '双击名称可重命名，双击备注可编辑备注。勾选多行可批量删除。' } }
  ],

  // 播放策略
  plans: [
    { element: '.toolbar .el-button', popover: { title: '新建策略', description: '创建一个播放策略，包含多个时段、素材队列和播放规则。' } },
    { element: '.el-table', popover: { title: '策略列表', description: '查看策略名称、生效范围、时段数、哈希值。可编辑、推送、删除。' } },
    { element: '.el-table__row .el-button:nth-child(2)', popover: { title: '推送策略', description: '点击「推送」通过 MQTT 通知设备切换到该策略。' } }
  ],

  // 系统配置
  config: [
    { element: '.el-tabs', popover: { title: '系统配置', description: '配置 MQTT 连接参数、缓存策略、素材域名、心跳间隔、修改密码。' } },
    { element: '.el-tabs__content', popover: { title: '配置项', description: '修改后点击「保存配置」生效，修改会记录到业务日志。' } }
  ],

  // 版本管理
  versions: [
    { element: '.toolbar', popover: { title: '上传 APK', description: '填写版本号、版本码、更新日志，选择 APK 文件上传。' } },
    { element: '.el-table', popover: { title: '版本列表', description: '查看已上传的版本，可发布/取消发布。设备端检测到新版本会提示更新。' } }
  ],

  // 业务日志
  logs: [
    { element: '.el-form', popover: { title: '筛选日志', description: '按设备 SN、事件类型、是否成功、时间范围筛选业务日志。' } },
    { element: '.el-form .el-button:nth-child(2)', popover: { title: '导出 CSV', description: '将筛选结果导出为 CSV 文件。' } },
    { element: '.el-table', popover: { title: '日志列表', description: '查看设备注册、审核、播放、指令等业务事件的详细记录。' } }
  ]
}
