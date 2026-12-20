# Contributing

## 标准开发流程

所有问题和功能变更统一遵循：

1. **先创建 GitHub Issue**：写明背景、目标、范围和验收标准。
2. **创建 Issue 分支**：使用 `issue/<issue-number>-<short-slug>` 命名，不直接在 `master` 开发。
3. **实现与测试**：提交代码前运行受影响模块的测试、构建和静态检查。
4. **创建 Pull Request**：PR 描述关联 Issue，列出改动、验证结果和已知限制。
5. **审查后合并**：只有 PR 审查通过后才合并到 `master`。
6. **版本发布**：合并后单独创建版本提交和语义化 tag；确认 CI、APK 和 SHA-256 校验文件成功后关闭发布 Issue。

## 提交约定

- 提交标题使用简短的 `type: summary` 格式，例如 `fix: validate device bootstrap credentials`。
- 不在提交正文中写入密码、Token、私钥或本地 `.env` 内容。
- 需求、修复和发布都应能通过 Issue/PR 追溯。

## 环境变量

开发和生产环境都必须显式配置环境差异。`REQUIRE_HTTPS` 可以按网络条件设置为 `true` 或 `false`，不要在代码中假设生产环境一定启用或一定禁用 HTTPS。
