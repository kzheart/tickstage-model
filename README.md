# Tickstage Model

Paper 1.21.11、Java 21 的独立模型插件。当前版本是开发预览版。将含内嵌或外置 PNG 的 Blockbench 方块与网格模型转换为 Java 版物品模型资源包，默认用纯发包的虚拟 ItemDisplay 播放骨骼动画。无需安装 Tickstage Mobs、Skill 或客户端模型 Mod。

## 构建

在本仓目录运行 `./package.sh`。需要 JDK 21、Maven、稳定版 Rust 以及 Git。Cargo 从锁定的 Tickstage 公开提交构建模型解析与物品打包库，无需在旁边检出主仓。`./verify.sh` 生成测试模型并将 Java 计算出的每个部件和右手挂点与 Rust 结果对照。

- `target/TickstageModel-<平台>.jar` 携带编译器，适用于构建机同平台的 macOS 或 Linux。服务器数据目录需允许执行程序。不要把 macOS 产物直接放上 Linux。
- `target/TickstageModel.jar` 只含 Java 运行时。可在其他机器运行 `compiler/target/release/tickstage-modelc blueprints compiled`，输出目录必须尚不存在。将整个 compiled 目录放进插件数据目录，保留空的 blueprints 目录。

## 服主快速开始

1. 只选择一个 JAR 放入 plugins。在 `plugins/TickstageModel/blueprints/` 下放入可信来源的模型，如 `guardian.bbmodel`。文件名用小写字母、数字和单下划线。可分子目录，文件名在所有目录中必须唯一。可选的 `blueprints/base.zip` 用于合包，路径冲突且内容不同时拒绝整批。
2. 首次启动生成配置。要在本机试玩，将 `config.yml` 的 `http-port` 设为未占用端口并重启。默认监听回环地址。远端玩家需要能访问的下载地址，例如经反向代理提供 `https://assets.example.org/{sha1}.zip`，将这个模板填入 `pack-url`。也可以保持内置服务关闭，单独托管 packs 目录下的 ZIP。只公开资源包，勿公开插件数据目录。
3. 执行 `/tmodel reload`，查看控制台和 compiler.log。编译、解析或哈希校验失败时继续使用原模型。无模型文件时尝试读取 compiled 目录。相同包和地址不重复推送，兼容的模型保留实例 ID 和循环动作的播放时钟。循环层按动画名和遮罩骨骼名重新绑定，缺失的覆盖层丢弃，第 0 层绑定失败时尝试 idle。单次动作、保持动作与淡入淡出不延续。删除模型会关闭对应实例。部件数量、物品键或发光模式变化时，保留实例 ID 并重建显示部件。超出部件预算则拒绝重载。
4. 用 `/tmodel list` 检查模型名。玩家执行 `/tmodel spawn guardian` 后走开观察。默认不向未加载资源包的玩家显示部件。仅在有外部机制保证客户端已加载时设置 `assume-pack-loaded: true`。

## 命令与服务

管理权限为 `tickstage.model.admin`，默认 OP。下表省略命令前缀 `/tmodel`。

| 命令 | 行为 |
| --- | --- |
| list / reload | 查看模型、实例和部件数，或异步重载 |
| spawn <模型> [世界 x y z] | 在已加载区块创建临时摆件 |
| attach <模型> <生物 UUID> | 绑定非玩家生物，保留真实受击目标 |
| play <实例 UUID> <动画名> [once/loop/hold] [层] [过渡刻数] [骨骼名] | 默认第 1 层单次播放，骨骼名选择自身及全部子骨骼 |
| stop <实例 UUID> [层] [过渡刻数] | 停止指定层并淡出，默认立即停止第 1 层 |
| locator <实例 UUID> <挂点> | 读取当前世界坐标 |
| interact <实例 UUID> [宽 高 动画名 或 off] | 给独立摆件设置主手右键动画，省略参数查询状态。宽高单位为格，均须大于 0 且不超过 8。 |
| head <实例 UUID> <骨骼名或 off> [左右上限 上下上限] | 绑定生物后将视线叠加到指定骨骼，角度单位为度，默认 75 和 45。 |
| finish <实例 UUID> <动画名> <最大刻数> | 从宿主解绑、禁用交互，播放退场并自动清理。最大刻数为 1–6000。 |
| remove <实例 UUID> | 销毁模型，保留宿主 |

在主线程用 Bukkit ServicesManager 获取 `dev.tickstage.model.ModelApi`。引用插件声明依赖 TickstageModel，编译时使用 provided，不要将 API 重复打包。实例支持 0–7 层、ONCE/LOOP/HOLD、挂点世界矩阵和幂等关闭。第 0 层默认尝试播放 idle。区块卸载时模型暂停播放并释放实体，保留实例 ID 并释放展示额度。区块重新加载后尝试恢复，额度不足时进入等待队列，额度释放或重载后重试。宿主死亡、模型不兼容或插件关闭后需重新创建。

例如，先执行 `/tmodel play <实例 UUID> walk loop 0`，再执行 `/tmodel play <实例 UUID> cast loop 1 5 arm_r`。右臂在 5 tick 内过渡到施法动作，其他骨骼继续行走。用 `/tmodel stop <实例 UUID> 1 5` 淡出。骨骼名必须唯一且与模型一致。旧版预编译目录需重新编译才能按骨骼名播放。

绑定生物后，可调用 `ModelApi.Instance.turnLimit(每刻角度)` 限制模型每刻的水平转角。取值大于 0 且不超过 180，默认 180，直接跟随宿主。TickstageMobs 为绑定的 TickstageModel 实例设置每刻 18°。模型和挂点共用同一朝向，跨过 ±180° 时沿短边转动。独立摆件不受影响。

## 在 Blockbench 标记战斗动作

在动画的 Effects → Sound 轨道添加关键帧，在 `effect` 字段填写下表中的保留名。按每秒 20 刻取最近整数，建议时间轴吸附设为 20。标记编译到 `models.json` 的 `combat` 字段，不会作为声音播放。正常的 `minecraft:*` 音效仍可与标记放在同一刻。

| 保留名 | 用途 | 横扫示例 | 投掷示例 |
| --- | --- | --- | --- |
| `tickstage:release` | 结束前摇，扣费并开始冷却，飞行物在此刻发射 | 0.80 秒 | 1.20 秒 |
| `tickstage:hit` | 近战判定或生成区域 | 1.25 秒 | 省略，由碰撞决定 |
| `tickstage:end` | 收招结束，释放动作层 | 1.80 秒 | 1.80 秒 |

每个标记只能出现一次。战斗动作要求 `0 < release <= hit < end`，投射物要求 `0 < release < end`。标记不得超出动画长度。未标记的普通动作继续按原方式使用。旧版模型需重新编译才能读取新标记。

在主线程调用 `ModelApi.combat(宿主UUID, 动作名)` 获取单次动作，返回值可为空。各时间包含动画的起始延迟，未标记 hit 时 `hitTick()` 返回 -1。`start()` 成功后动作占用第 2 层，调用方应在结束或取消时 `close()`。若 `active()` 变为 false，应停止待执行的命中逻辑。挂起、解绑、重载都可能使动作失效。用 `ModelApi.locator(宿主UUID, 挂点名)` 获取当前姿态的世界坐标，挂点名应与 Blockbench Locator 一致。

## 当前兼容范围

- 每个模型最多 64 个部件，全服默认 1024 个部件，可调整 max-displays。max-instances 默认 4096，包含挂起和等待中的实例。list 中 reserved 只计活跃展示部件，waiting 是等待额度恢复的实例数。模型按 20 Hz 采样变换通道，运行时叠加动画。动态材质、动画事件、实时环境表达式尚未完整支持。
- Mesh 支持带静态贴图的三角面和四边面，按骨骼分组烘焙图集。折曲面拆为三角形，最多 2048 个可见网格面（拆分后）。网格上的序列帧贴图和多于四个顶点的面会拒绝编译。方块的纵向序列帧按 UV 比例识别，生成动画元数据保留顺序、间隔与插值。外置 PNG 按模型文件相对路径解析，必须位于 blueprints 内，单模型外置 PNG 合计上限 32 MiB。复杂模型应先检查 compiler.log 和实际客户端表现。
- Paper 1.21.11 默认使用服务端自带的 Netty，按玩家隐藏宿主外观和装备，保留原版碰撞与攻击。无需安装 PacketEvents 或 ProtocolLib。未知版本、绑定失败或关闭 packet-mask 时使用共享隐身，有人未加载资源包时绑定生物回退原版。独立摆件始终按玩家显示。暂不支持分部位判定和骑乘。
- virtual-displays 默认开启，重启生效。每个部件从原版分配器取一个 ID，仅向收到区块并加载资源包的玩家发包，绑定模型跟随宿主追踪，独立摆件范围为 64 格。世界中保留战斗宿主及按需创建的 Interaction。关闭开关或启动时无法绑定协议会使用世界中的 ItemDisplay。
- /tmodel list 的 displays 和 reserved 统计逻辑部件及其预算。/tmodel detail 里的 backend=virtual 表示纯发包，shown 表示当前收到模型的玩家数。用服务端命令 `execute unless entity @e[type=minecraft:item_display] run say ZERO_WORLD_DISPLAYS` 可在独立测试服交叉核对。
- distance-lod 默认开启。虚拟部件按玩家独立决定每 1、2、4 刻发一次更新。向外超过 34、50 格时降频，靠近到 48、32 格以内时升频。世界实体后端仍由最近玩家决定。挂点逐刻计算，切换动画和退场时优先更新。虚拟部件只保留最新姿态，网络通道不可写时推迟更新。
- viewer-update-budget 默认 256，表示每位玩家每刻的部件更新目标。按上一刻可见且最近 6 刻内有更新的模型部件数估算。根移动和姿态各计一次。超过目标时至少间隔两刻，超过两倍时至少间隔四刻。设为 0 可仅按距离控制。关闭 distance-lod 会同时关闭预算降频。以上是频率策略，不保证固定带宽。
- 用 `/tmodel detail <实例UUID>` 区分实例采样 frames 和虚拟部件发包。snapshots 为全量，deltas 为增量，transforms 为增量中的骨骼变换数，blocked 为通道不可写时推迟的次数。计数在部件重建后重置。压测方法见 [bench](bench/README.md)。
- 本地集成测试使用 mct.json 的独立 profile，需自行准备 Paper、客户端和已接受许可的测试服。运行目录、日志、原始蓝图和构建产物不进仓。

## 验证记录

在 Paper 1.21.11 build 132 与同版本 Fabric 测试客户端运行，客户端使用 MC Pilot 驱动，模型由服务端资源包提供。

- 将 hero_guardian、prism_colossus、lumen_sprite 放入 blueprints 及子目录，验证插件自带编译器、内置 HTTP 服务与客户端资源包加载。拒收资源包时绑定的尸壳恢复原版外观。
- 客户端远离直至服务器确认原区块已卸载，独立摆件和绑定生物的显示实体数由 20 降至 0，返回时恢复为 20。两个实例 ID 不变，恢复后施法与客户端攻击正常，尸壳生命值从 20 降至 19.06。清除后 displays 和 reserved 均为 0。
- 无效 bbmodel 编译失败时旧实例继续存在。损坏预编译资源包会被 SHA-1 校验拒绝。相同包的兼容重载保留实例 ID。
- 以上验收限单客户端与本机 macOS ARM64，未覆盖多玩家混用、大规模压力或其他操作系统。

- 对主仓去重后的 19 个样例连续两次打包，均生成 181 个部件且 ZIP 的 SHA-1 一致。客户端验证了外部贴图换帧、右臂遮罩、prism_ward 网格显隐重载（20 → 15 → 20 个部件且 ID 不变）。未逐个验收全部样例的画面。

### 独立摆件交互

在主线程调用 `instance.configure(new ModelApi.Instance.ClickBox(1.2f, 2.3f, "pulse"))`。同一个摆件最多创建一个交互实体，重复配置会更新它。传入 `null` 关闭交互。已关闭实例和绑定生物不接受配置。

其他插件可以监听同步的 `dev.tickstage.model.ModelInteractEvent`，读取 getPlayer()、getInstance()、getModel() 和 getClip()。取消事件会阻止默认第 1 层单次动画。回调里关闭或重新配置实例也会阻止旧动画播放。点击次数只统计成功启动的默认动画。冷却、权限和任务条件由调用方管理。

### 退场动作

在主线程调用 `instance.finish("death", 60)`。缺少动画、已关闭、已挂起、正在退场或时限无效时返回 false。成功后立即释放宿主索引，部件保留到动画末帧或时限。退场期间不接受新动作，显式关闭、区块卸载、资源包变化、模型删除或停服时立即清理。相同资源包且模型仍存在时，正在播放的退场会延续到结束。

宿主死亡触发 death-animation 指定的剪辑，默认 death，最多 200 刻。配置 death-animations 可按模型覆盖，例如 `death-animations: {vesper: death}`。设为空字符串或模型没有该剪辑时直接关闭。外部插件管理生命周期时，死亡路径不要抢先 close，非死亡移除仍应主动 close。模型生效时，确认死亡后会隐藏原版尸体，只向死亡时已经在追踪的玩家播放退场。原版回退状态下不补播退场。取消死亡和手工解绑不会隐藏活体。原版掉落由游戏和其他插件管理。

### 扩展原生发包版本

HostMask 管理每条连接的隐藏实体集合和 Netty 处理器。wire/HostProtocol 负责版本选择。新增版本时独立实现该接口，提供游戏编码器位置、玩家连接、初始标记、生成后的补包和元数据及装备的复制改写。在 resolve 中登记精确版本，避免猜测相邻版本兼容性。模型、动画和资源包逻辑无需引用 NMS。骨骼发包由 wire/DisplayProtocol 单独适配，两个功能可以分别启用。

执行 ./verify.sh 后，在目标版本用接受和拒绝资源包的两个客户端核对同一宿主的装备、攻击、重新追踪、解绑和死亡。连接每 10 刻检查一次，发现通道或管道位置变化时重建，异常期间可能短暂显示原版。其他网络插件组合需单独验证。

## 生物近战判定

在 TickstageModel 的 config.yml 中按模型 ID 选择启用，默认关闭。修改后重载并重新绑定生物。

```yaml
melee-boxes:
  vesper: {width: 3.5, height: 4}
```

每只启用的 Mob 使用一个不持久化的 Interaction。判定箱从脚底向上，宽高随宿主缩放，单边上限 8 格。只转发已看到模型、瞄准判定箱、处于交互距离且能看到宿主的玩家近战攻击。玩家直接攻击宿主的原有流程保留。由原版攻击流程和战斗插件处理伤害、冷却和仇恨。判定箱不会扩大寻路碰撞或投射物命中范围。退场、卸载或移除模型时清理交互实体。`/tmodel detail` 的 attacks 统计转发尝试次数，实际伤害以宿主受伤事件为准。
