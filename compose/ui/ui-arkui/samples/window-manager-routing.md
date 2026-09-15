# OHOS 多实例全局方向请求（1.9.2 适配）

本补丁适配自 1.12 的提交 `49e724b4a6647b0b13fc2f7a25c3bf933bf62eec`，
目标基线为 `develop-1.9.2-OH` 的 `64e729669ef02da863da5bf9c7a9911009e46999`。

它只修复多个 Compose Host 共存时的全局方向请求路由，
不包含截图、旋转动画、临时背景或截图参与者协调器。

## 业务接入

现有用法无需增加参数，`rotationParticipant` 默认 `true`。
正常 RouterPage 的显示/隐藏会沿 Controller 生命周期自动更新资格。
本补丁同时修复公版自动监听中的页面身份匹配：由 Compose 组件的
`queryRouterPageInfo()` 获取所属页 `pageId`，只处理该实例的显示/隐藏事件。
不能直接比较 `router.getState().path` 与观察事件的 `path`：设备上分别出现
`pages/` 与 `pages/MultiInstanceRoutingRegression.js`；即使统一路径格式，
同一 URL 的两个 Router 页面仍然需要通过不同 `pageId` 区分。

该查询与 Router 观察 API 要求 API 12 或以上。Host 在初始化时尝试绑定页面，
如果节点尚未挂上页面，会在 `onDidBuild` 和后续 Router 事件到达时重试自己的查询。
绑定时同步所属页面的当前显示/隐藏状态，并去重重复通知。
未知归属时不借用当前栈顶页面或广播事件来猜测归属；没有 Router 所属页的容器
仍应使用下文的显式参与状态。Host 销毁前清掉 Controller 和查询回调，
注销监听期间或之后到达的事件不会重新激活退出中的实例。

Tab、Swiper、预加载或其他无法由 RouterPage 生命周期反映可见性的容器，
应通过响应式状态显式告诉框架哪些 Host 参与全局方向请求：

```typescript
@State private currentTab: number = 0

// 在各自的页面布局中传入对应状态：
Compose({
  controller: this.firstController,
  rotationParticipant: this.currentTab === 0
})
Compose({
  controller: this.secondController,
  rotationParticipant: this.currentTab === 1
})
```

它只控制全局请求接收资格，不隐藏组件、不暂停渲染，
也不屏蔽系统已经发生的旋转事件。直接使用实例级方向接口仍作用于该实例的窗口。
Kotlin 与 ArkTS 代码必须一起升级，旧 HAR 不发送新注册消息。

## 路由规则

1. Kotlin Manager 创建时只注册消息接收器，尚不取得全局请求资格。
2. ArkTS Manager 等真实主窗口就绪并安装事件监听后，发送 `windowId,1` 或 `windowId,0`。
3. Kotlin 合并三项条件：窗口已就绪、页面可见、业务允许参与。
4. 全局 setter 选择最近取得参与资格的存活 Manager；重复注册不会抢占。
5. 当前 Host 隐藏、退出参与或销毁后，自动选择其余符合条件的实例。
6. 没有符合条件的实例时，仅缓存最新一条方向偏好；有实例重新具备资格时提交一次。
7. ArkTS 的注销消息为 `windowId,-1`。Fusion 和 Skia 都在帧与 Controller 清理前发送，
   Kotlin Controller 也在通知销毁生命周期前移除注册，重复清理安全。
8. 已销毁 Manager 不允许被迟到的窗口回调、属性变化或注册消息复活；
   新的组件生命周期应创建新的桥接 Manager。

窗口获取或 Window ID 查询失败不会终结仍存活的 Host。ArkTS 将窗口与 ID 获取、
监听安装、注册发布收口到同一个完成流程；首次异步请求失败后，后续成功的同步查询
也可以完成注册。初次异步请求仍在进行时，同步查询不提前发布就绪。

未就绪期间只有一个方向注册获取任务和一个互斥的恢复定时任务，失败后的重试间隔为
250、500、1000、2000 ms，之后维持 2000 ms，直到就绪或销毁；不在正常已就绪路径轮询。
窗口显示/恢复事件、再次初始化、参与状态更新也能触发恢复，但不会并发创建多个注册获取任务。
就绪和销毁均取消定时任务；销毁后迟到的定时回调和窗口结果不能恢复资格。
恢复成功后只安装一组窗口监听并发布首次注册，保留最新参与状态；可选旋转监听不受支持时
仍沿公版回退路径完成注册。

注册表使用实例身份比较，并记录窗口 ID。兼容的全局 API 没有窗口参数，
多个窗口同时有可见 Host 时仍按上述最近激活规则选择，不保证等于操作系统焦点窗口。
同一页面多个 Host 都可见且都参与时，也按这个规则决定唯一的全局请求入口；
系统旋转通知继续逐实例投递。

## 公版专有逻辑的保留

- Kotlin 放在 `ohosArm64Main`；纯注册表测试放在公版已有的 `ohosTest`。
- 保留 RouterPage → Controller 的生命周期链路和 Fusion PreCompose 初始化路径，
  将公版共享 Host 的路径比较修正为组件所属页的 `pageId` 匹配。
- 页面显示/隐藏直接更新 Kotlin Manager，因此早于 ArkTS 窗口准备完成的隐藏状态不会丢失。
- 不引入 1.12 的 `ComposeLifecycleMode`、`lifecycleMode`、`hostInitialized`。
- 保留公版四方向映射、折叠状态、刷新率和物理方向查询。
- 全局方向偏好及其 State 优先跟随实际请求接收者；没有参与者时仍可通过存活窗口查询。
- Window ID 与页面 DPI 的选择独立于旋转参与资格：优先使用最近可见的存活 Host，
  全部隐藏时允许用存活窗口回答信息查询。退出旋转参与不会清掉其窗口信息。
- 当前窗口 Host 被销毁时，DPI CAPI 缓存恢复到剩余存活窗口；最后一个移除才清空。
  实例查询不会借用其他窗口的 ID；隐藏实例的迟到 ID 不覆盖当前选择。
- 本注册表沿用 UI 线程调用约定，不新增跨线程同步或窗口焦点检测。

## 回归关注点

源集中的 `WindowManagerRegistryTest` 覆盖销毁回退、显示/隐藏、参与资格、
窗口筛选、重复注册和实例身份。集成验证还应覆盖：

- A、B 同屏，销毁 B 后 A 的全局方向请求仍成功。
- 先隐藏再完成窗口注册，隐藏实例不能取得资格。
- 全部不参与期间的多次请求，只在恢复后提交最后一次。
- 销毁过程同步发起新方向请求，不再经过退出中的桥接。
- 销毁前未完成的 `getMainWindow`、刷新率回调不能恢复旧实例。
- 不参与旋转的 Host 仍能读取 Window ID、物理方向，并接收实际旋转事件。
- 不同 Window ID 的 Host 切换和销毁后，页面 DPI 缓存正确恢复、最终清空。
- Router 页面被纯 ArkUI 页面覆盖时，方向请求保持待处理；返回后才恢复提交。
- 同一 URL 连续入栈两个页面实例：前页隐藏、后页退出参与时没有合格请求入口；
  后页恢复参与或返回前页时再提交缓存请求。
- 首次窗口/ID 查询失败后，无需销毁 Host 即可自动恢复或通过成功的同步查询恢复注册。
- 恢复期间重复初始化/前台事件不会重复安装监听；销毁会取消重试并忽略迟到的窗口结果。
- Fusion 与 Skia 两种渲染后端均编译，并分别补充设备回归。

`compose/ui/ui-arkui/tests/RouterPageLifecycleTest.cjs` 用系统边界替身执行实际 Host 源码，
覆盖路径格式差异、同 URL 实例隔离、初始隐藏、延迟绑定、重复事件与销毁期间迟到事件。
在仓库根目录运行（需要 Node.js 与 TypeScript）：

```bash
TYPESCRIPT_PATH=/path/to/typescript node compose/ui/ui-arkui/tests/RouterPageLifecycleTest.cjs
TYPESCRIPT_PATH=/path/to/typescript node compose/ui/ui-arkui/tests/WindowStageManagerRecoveryTest.cjs
```

此回放不能替代 ArkTS 编译或设备验证。验证“返回后重放”时，必须先确认隐藏期间
没有提交方向请求，不能仅依据返回后的最终横屏状态判断成功。

`WindowStageManagerRecoveryTest.cjs` 使用手动时钟回放实际 Manager 源码，覆盖首次 Promise
拒绝/同步抛错、首次属性读取失败、无效 ID、自动和同步恢复、退避上限、参与状态变化、
初始化重入、监听去重和恢复过程中销毁。系统边界的异常由测试注入，不代表真机发生频率。

回退时应整体撤销本补丁并重新构建配套 Kotlin 与 HAR。
`rotationParticipant=false` 只退出全局方向请求资格，不是恢复旧实现的开关。
