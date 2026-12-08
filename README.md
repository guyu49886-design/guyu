# guyu
我的

---

## Allin One（内置 failover 版）

这是 [All-in](https://github.com/xunianooo/All-in) 的一个分支，把原 LSPosed 模块 AllInFailover 的多平台额度轮转逻辑**直接内置到源码**，不再依赖 LSPosed hook。

### 改动
- `GatewayServer.accountSwitchAllowed`：去掉 `executionUnknown` / `protocolFailure` / `stopFallback` 的前置阻断，并把 `5xx` 与网络错误（`status <= 0`）纳入可换号范围。
- `GatewayServer.forwardAttempt` 之后：清零 `stopFallback` 与 `executionUnknown`，让一次失败后继续尝试下一个平台（等价原模块的 ClearHook）。
- `app/build.gradle`：`isolatedTestInstall` 支持用 `isolatedTestSuffix` 自定义隔离包名，便于与官方版共存测试。

### 构建
```bash
./gradlew assembleRelease
./gradlew assembleDebug -PisolatedTestInstall -PisolatedTestSuffix=.test
```

### 说明
- 包名与官方版一致时为 `com.gaeul.allin`，签名必须与官方证书一致才能覆盖升级；本仓库默认不包含私钥。
- 隔离测试包（如 `com.gaeul.allin.test`）与官方版数据独立，可共存验证。
