# EGG & Ping Home · Android

家庭服务的 Kotlin / Compose 客户端。只需一个可信的 HTTPS 服务根地址。第三方服务的账号、密钥和任务调度保留在家庭后端。

## 安装和使用

1. 在 [Gitea Actions](https://gitea.eggleader.site/eggleader/home_android/actions) 打开成功运行的 **Android verification and APK**，下载并解压 `home-android-apk`。根据 `REVISION` 确认提交，使用 `shasum -a 256 -c SHA256SUMS` 核验文件。
2. 在 Android 8.0 或更高版本安装 `home-android-debug.apk`。CI 使用调试签名，适合家庭内测。不同运行器可能生成不同证书，后续覆盖安装需签名一致。
3. 输入 HTTPS 根地址，如 `https://home.example.com`。服务需要受系统信任的证书。不要附加 `/api/v1`。使用私网地址时，按需在登录页允许[局域网连接](https://developer.android.com/privacy-and-security/local-network-permission)。
4. 使用手机号或昵称、密码登录。启用了双重验证的账号继续输入动态码或恢复码。离线冷启动时，重连并核对身份后才能查看私有内容。
5. “我的”可调整外观、管理设备和开启提醒。桌面长按后从系统小组件菜单添加家庭待办。音乐通过家庭服务代理播放，可使用通知栏、耳机和锁屏控制。

客户端请求 `GET /api/v1/mobile/capabilities`。返回 404 时兼容已有的网页登录接口。此模式使用原 JWT，过期需重新登录，退出仅清除本机凭据。家庭成员、移动会话、个人收件箱和推送需要[后端移动扩展](https://gitea.eggleader.site/eggleader/home_backend/src/branch/main/docs/mobile.md)和迁移 `086`。旧版后端仍按原有管理员策略授权，给家人开通账号前先核对后端版本和权限。

## 功能和边界

| 阶段 | 入口 | 行为 |
|---|---|---|
| A | 登录、总览、入库任务 | 检查用户和权限，先取待办，再独立读取各模块。保留过期标记和最后成功时间，查看本人任务详情与处理建议 |
| B | AI 中枢 | 显示额度、重置时间和开发机状态。前台共享两条 SSE，离开页面断开，异常时先补读快照再退避重连 |
| C | 追踪、下载记录、下载器、站点 | 查找本人订阅，确认范围后提交服务端指纹。可查看下载进度、暂停和恢复普通下载、查看站点快照。受保护任务只读 |
| D | 我的、收件箱、音乐、小组件 | 管理身份与登录设备。按当前账号补读提醒，支持可选的 [UnifiedPush 分发器](https://unifiedpush.org/developers/implementations/)。Media3 队列、拖动与后台播放。桌面只显示待办摘要 |

**写入中断**　先在 Room 按登录代次和资源登记操作目标，再发送一次请求。同一资源未核对前不能重发，其他资源仍可操作。资源已删除或不可见时结束该条核对，网络错误时保留记录。如果响应丢失，点“核对状态”只查询当前状态。对冲突重新查看范围后再决定。不要仅凭页面提示推断同一时间其他客户端是否已修改过数据。

**数据存放**　Android Keystore 保护 AES-GCM 密钥，凭据密文放在禁止备份目录。Room 按登录代次保存摘要和未决操作，DataStore 保存服务根地址和外观。账号能力、任务内容、AI 明细和音乐 Cookie 只在内存中。退出后清除本机登录状态并尝试撤销远端会话，失败时显示提示。

**提醒**　用户主动开启，申请系统通知权限。WorkManager 每 15 分钟请求一次可延迟同步，实际时间由系统决定。服务端配置允许的推送源后可选分发器。推送仅触发读取，收件箱列表从新到旧，增量同步从旧到新。锁屏隐藏详情。

## 工程与验证

| 模块 | 职责 |
|---|---|
| `:core:model` | 权限、路由白名单、业务与错误状态 |
| `:core:network` | Retrofit、OkHttp、JSON 契约、SSE 和音乐源限制 |
| `:data` | 会话轮换、权限复核、仓库、Room、DataStore、Android Keystore |
| `:app` | Compose、ViewModel、后台同步、通知、Media3 和桌面小组件 |

本机使用 JDK 21，CI 使用 JDK 25。通过仓库的 Gradle Wrapper 构建，Android SDK 平台 37.0 和 Build Tools 36.0.0。设置 `ANDROID_HOME` 后运行以下命令。

```sh
./gradlew testDebugUnitTest lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
```

CI 在推送到 main、合并请求或手动运行时触发。它会编译设备测试包，在 JVM 跑单元测试和 Lint，核对主包签名、包名和可启动 Activity，上传 APK 和报告。

设备测试在隔离模拟器运行，使用独立测试 APK 内生成的临时 HTTPS 证书、虚拟账号、服务端快照和合成静音音轨。测试会重置该模拟器里的应用数据，不连接生产服务。请只连接专用模拟器后执行。

```sh
./gradlew :app:connectedDebugAndroidTest
```

## 第 5 阶段发布方式

从 1.1.0 起调试包使用 `com.eggleader.home.debug`。原 1.0.x 内测包与正式版同名但证书不同，不能覆盖。换装前先核对未决任务、验证登录与二次验证方式，记下服务地址。用户确认卸载旧调试包后再安装正式版。本地凭据、偏好会清除，家庭服务上的订阅不受影响。

版本账本 `ci/versions.json` 只允许追加，Gradle 与标签检查读取同一个版本。主线和标签构建运行单测、Lint、两种包与 API 26/37 隔离模拟器设备测试。主线通过后由本机独立的 SSH 发布密钥签署版本标签。受信任的部署节点检查签名、主线提交、产物提交、应用标识与版本，使用两把不同的密钥签 APK 和版本清单。签名材料只保存在仓库外受限目录，禁止上传到产物、缓存、提交或工作日志。

标签作业复核已签名包，在两套模拟器安装启动。首次只演练同版本重装，后续从上个正式版升级。通过后创建私有发布，上传文件与摘要，最后原子切换后端目录。失败重跑复用本标签暂存产物。需撤回时先移走后端的 latest.json，再停止分发对应版本。已安装设备用更高版本修复。

正式应用进入前台后按 24 小时周期检查，也能在“我的”手动触发。下载仅访问当前家庭服务，按清单签名、有效期、SHA-256、包名、版本码和双方签名证书复核后交由系统安装。诊断只记录最近 7 天内至多 200 条本地脱敏错误，预览后才可分享。
