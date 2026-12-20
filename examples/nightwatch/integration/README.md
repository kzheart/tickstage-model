# 夜枭施法联调

此示例需要支持 `provider: tickstage` 的 TickstageMobs 和支持独立技能包的 TickstageSkill。仅安装 TickstageModel 时，仍可按上级说明独立展示模型。示例会对范围内的生存玩家造成魔法伤害，请在测试世界使用。

1. 按上级说明安装夜枭并接受资源包。确认 `/tmodel list` 包含 vesper。
2. 将 nightwatch 整个目录放入 plugins/TickstageSkill/packs/。将 mobs.yml 的 watch 和 watch_bolt 条目并入 plugins/TickstageMobs/mobs.yml 的 mobs 下，保留原有模板。
3. 重启测试服，核对 `/tskill packs` 包含 nightwatch，`/tmobs validate` 无缺失依赖。
4. 在开阔处执行 `/tmobs spawn watch`，记下返回的生物 UUID。生存玩家站在约 7 格外。在控制台执行 `tmobs inspect <生物UUID>` 查看 attached、modelStatus、castResult 和 animations。
5. 检查准备阶段与释放阶段。准备持续 34 tick，首次成功释放后 cast 增加一次。另生成一只，在 PREPARING 时执行 `tmobs control <生物UUID> stun 100`，中断时不应播放本次 cast。最后执行 `tmobs remove <生物UUID>` 并检查展示实体数回到原值。

技能决定伤害和释放时刻。Mobs 观察施法结果后通知 Model 播放动画。这里的 cast 是释放后的表现，动画关键帧不参与伤害结算。不要将生物 UUID 当作模型实例 UUID。

## 星矢与挂点

用 `/tmobs spawn watch_bolt` 测试弹道。夜枭的面具跟随宿主头部，`castWindup` 在第 2 层播放 charge，打断或释放时用 3 tick 淡出。正常释放才会在第 1 层播放 cast。通过 `/tmodel detail <模型UUID>` 查看 scale、tracking、动画效果次数 cues 和成功读取挂点的次数 attachments。将宿主的 minecraft:scale 调至 1.5，检查心核和弹道起点是否一起移动。

技能的 projectile.locator 指定 heart。挂点不可用、偏移超过 8 格或中间有方块遮挡时，Skill 沿用默认起点。装有旧版 Model 时也会回退。锁定目标的弹道重新瞄准目标中心，手动瞄准保留原方向。

编译器每段动画最多接收 64 个效果键。支持 minecraft 命名空间的声音和 enchant、end_rod、flash 三种 minecraft 粒子。空挂点使用模型原点。无法解析的挂点和不支持的效果会在编译时提示并跳过。脚本不会执行。
