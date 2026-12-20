<template>
  <router-view />
</template>

<style>
* { margin: 0; padding: 0; box-sizing: border-box; }
html, body, #app { height: 100%; }
body { font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', 'PingFang SC', 'Microsoft YaHei', sans-serif; }

/* ================= 全局交互手感 =================
   动效参数集中在这里，方便统一微调；只动 transform / opacity / 颜色，不改宽高。 */
:root {
  --dur-fast: 140ms;      /* 小元素、按压反馈 */
  --dur-base: 200ms;      /* 按钮、输入框、标签 */
  --dur-panel: 320ms;     /* 卡片、弹窗、抽屉 */
  --ease-out: cubic-bezier(.22, .8, .28, 1);   /* 进场 */
  --ease-in: cubic-bezier(.4, 0, 1, 1);        /* 退场 */
  --ease-soft-back: cubic-bezier(.34, 1.16, .64, 1); /* 轻微回弹，超调 < 8% */
}

/* 按钮：按下时整颗按钮轻微内缩，松开回弹；悬停只改层级感的阴影 */
.el-button {
  transition: transform var(--dur-fast) var(--ease-out),
              background-color var(--dur-base) var(--ease-out),
              border-color var(--dur-base) var(--ease-out),
              box-shadow var(--dur-base) var(--ease-out);
}
.el-button:not(.is-disabled):active { transform: scale(.96); }
.el-button.is-link:not(.is-disabled):active { transform: none; opacity: .7; }

/* 输入框：聚焦时描边颜色平滑过渡，不做尺寸跳动 */
.el-input__wrapper, .el-textarea__inner, .el-select__wrapper {
  transition: box-shadow var(--dur-base) var(--ease-out), background-color var(--dur-base) var(--ease-out);
}

/* 表格行：鼠标划过时有一层很淡的底色位移感，不做整行缩放避免文字抖动 */
.el-table__body tr > td { transition: background-color var(--dur-base) var(--ease-out); }

/* 标签：状态切换时颜色渐变而不是硬切 */
.el-tag { transition: background-color var(--dur-base) var(--ease-out), color var(--dur-base) var(--ease-out); }

/* 弹窗：入场轻微上浮放大，退场快速淡出（Element 默认是生硬的 scale） */
.el-dialog, .el-drawer { will-change: transform, opacity; }
.dialog-fade-enter-active .el-dialog { transition: transform var(--dur-panel) var(--ease-soft-back), opacity var(--dur-panel) var(--ease-out); }
.dialog-fade-leave-active .el-dialog { transition: transform var(--dur-base) var(--ease-in), opacity var(--dur-base) var(--ease-in); }

/* 骨架/加载遮罩：淡入，避免出现瞬间白闪 */
.el-loading-mask { transition: opacity var(--dur-base) var(--ease-out); }

/* 分页、下拉菜单项：轻量淡入 */
.el-dropdown-menu { animation: ad-pop-in var(--dur-base) var(--ease-out); }
@keyframes ad-pop-in {
  from { opacity: 0; transform: translate3d(0, -4px, 0); }
  to { opacity: 1; transform: translate3d(0, 0, 0); }
}

/* 尊重系统的「减少动效」设置 */
@media (prefers-reduced-motion: reduce) {
  .el-button, .el-input__wrapper, .el-textarea__inner, .el-select__wrapper,
  .el-table__body tr > td, .el-tag, .el-loading-mask { transition-duration: 1ms !important; }
  .el-button:not(.is-disabled):active { transform: none; }
  .el-dropdown-menu { animation: none; }
}

/* 移动端全局适配：表格横向滚动、卡片内边距缩小、对话框宽度自适应 */
@media (max-width: 767px) {
  .el-table { font-size: 12px; }
  .el-dialog { width: 95% !important; max-width: 95vw; margin-top: 5vh !important; }
  .el-card { --el-card-padding: 12px; }
  .el-form--inline .el-form-item { margin-right: 0; margin-bottom: 8px; }
  .el-pagination { justify-content: center; flex-wrap: wrap; }
  /* 弹窗内表单 label 换行显示，避免挤压输入框 */
  .el-dialog .el-form-item { display: block; margin-bottom: 14px; }
  .el-dialog .el-form-item .el-form-item__label { width: auto !important; text-align: left; margin-bottom: 4px; }
  .el-dialog .el-form-item .el-form-item__content { margin-left: 0 !important; }
  /* 工具栏按钮换行 */
  .toolbar { flex-wrap: wrap; }
}

/* driver.js 引导弹窗移动端适配（挂载到 body，需全局样式） */
.guide-popover-mobile {
  max-width: 92vw !important;
  border-radius: 10px !important;
}
.guide-popover-mobile .driver-popover-title {
  font-size: 15px !important;
}
.guide-popover-mobile .driver-popover-description {
  font-size: 13px !important;
  line-height: 1.5 !important;
}
.guide-popover-mobile .driver-popover-footer button {
  font-size: 13px !important;
  padding: 6px 10px !important;
}

/* 移动端抽屉导航深色主题（el-drawer teleport 到 body，scoped 样式无法命中，必须全局） */
.mobile-drawer .el-drawer,
.el-drawer.mobile-drawer {
  background-color: #1f2a3d !important;
}
.mobile-drawer .el-drawer__header,
.el-drawer.mobile-drawer .el-drawer__header {
  display: none;
}
.mobile-drawer .el-drawer__body,
.el-drawer.mobile-drawer .el-drawer__body {
  padding: 0 !important;
  background-color: #1f2a3d !important;
  display: flex;
  flex-direction: column;
}
.mobile-drawer .el-menu,
.el-drawer.mobile-drawer .el-menu {
  border-right: none !important;
  flex: 1;
  background-color: #1f2a3d !important;
}
.mobile-drawer .el-menu-item,
.el-drawer.mobile-drawer .el-menu-item {
  background-color: transparent !important;
  color: #a3b1c6 !important;
}
.mobile-drawer .el-menu-item:hover,
.el-drawer.mobile-drawer .el-menu-item:hover {
  background-color: #2a3648 !important;
}
.mobile-drawer .el-menu-item.is-active,
.el-drawer.mobile-drawer .el-menu-item.is-active {
  background-color: #3b82f6 !important;
  color: #ffffff !important;
}
</style>
