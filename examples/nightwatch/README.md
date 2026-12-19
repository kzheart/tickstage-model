# 烛羽守夜人 · Vesper

![Paper 1.21.11 客户端实拍](preview.png)

原创悬浮夜枭。双翼、面具、星环、流苏和浮游星片各自运动。425 个方块、10 根骨骼、4 个挂点，编译为 8 个 ItemDisplay。模型内嵌 512×512 的主贴图和 128×128 的发光贴图。推荐预留宽 11 格、高 7 格的展示空间。

将 vesper.bbmodel 放入 TickstageModel 的 blueprints 目录，按主仓说明配置资源包并执行 `/tmodel reload`。在展示位置执行 `/tmodel spawn vesper`，记下返回的实例 UUID。默认朝向南，建议从南侧约 5.5 格处观看。

| 命令 | 动作 |
| --- | --- |
| `/tmodel play <UUID> idle loop 0` | 悬浮，默认播放 |
| `/tmodel play <UUID> walk loop 2 8` | 展翼飞行 |
| `/tmodel stop <UUID> 2 6` | 收翼 |
| `/tmodel play <UUID> cast once 1 4` | 蓄力、展翼、转动星环 |
| `/tmodel play <UUID> hurt once 3` | 受击 |
| `/tmodel locator <UUID> heart` | 查询胸前星核坐标 |

另外三个挂点为 gaze、tip_east、tip_west。预览图中的建筑、环境光和粒子来自测试世界，模型文件只含角色本身。内嵌贴图的亮部使用原版亮度表现，不会自动照亮周围方块。

## 双星灯 · Sidera

![夜枭和双星灯实拍](ensemble.png)

星灯可以单独使用。请保留整个 sidera 目录，包含 sidera.bbmodel、fire.png 和 crystal.png。金色灯芯使用插值的八帧序列贴图，底部水晶使用三角网格。每盏灯使用 4 个 ItemDisplay，整组共 16 个。

执行 `/tmodel spawn sidera`，用星灯的实例 UUID 执行 `/tmodel play <UUID> pulse once 1 4`。可查询 wick 和 pendant 两个挂点。建议在夜枭左右各约 3.5 格放置一盏灯，从南侧约 6 格处观看。

## 预编译包使用方法

若使用随附的预编译发行包，在 Java 21、Paper 1.21.11 空白测试服中，将 runtime/TickstageModel.jar 放入 plugins，将 compiled 目录放入 plugins/TickstageModel，保持该插件的 blueprints 为空。首次启动生成配置，本机测试可设置 http-port 为 25985 后重启并接受资源包。内置服务默认只监听本机，远端客户端需要配置可访问的 pack-url。请勿覆盖现有模型库。

如需编辑，请改用带编译器的插件，将发行包的 blueprints 内容放入插件同名目录并重载。无需同时安装两个 JAR。实拍中的神殿、粒子和场景照明不包含在发行包内。

## 右键点灯

生成星灯后执行 `/tmodel interact <UUID> 1.2 2.3 pulse`。已加载资源包的玩家可用主手右键播放一次第 1 层动画。用 `/tmodel interact <UUID>` 查看交互状态和成功次数，用 `/tmodel interact <UUID> off` 关闭。每盏启用的灯增加一个 Interaction 实体，随摆件卸载和恢复。重载删除对应动画时自动关闭。绑定生物不支持此命令。

## 收翼退场

夜枭提供 2.8 秒的 death 动画。对已生成的夜枭执行 `/tmodel finish <UUID> death 60`，它会收翼、转动星环并缩小消失。绑定普通生物后，宿主死亡自动触发该动画。若由其他插件管理生物，死亡时应允许 Model 接管播放，主动 remove 则立即清理。

三插件联调配置见 integration 目录。需另外安装带 Tickstage 模型桥的 Mobs 和支持技能包的 Skill。

## 头部独立转向

对绑定生物的夜枭执行 `/tmodel head <模型UUID> mask 35 18`，身体跟随宿主躯干，面具跟随宿主视线。左右最多偏转 35°，上下最多偏转 18°，角度叠加在已有动画上。用 `/tmodel head <模型UUID> off` 关闭。独立摆件没有宿主视线，不接受此命令。

Java 调用为 `instance.trackHead("mask", 35, 18)`。传入 null 关闭追踪。重载按骨骼名匹配，丢失或重名时关闭。追踪不会替生物选择目标。
