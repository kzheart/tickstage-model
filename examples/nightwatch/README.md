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
