# 夜枭施法联调

此示例需要支持 `provider: tickstage` 的 TickstageMobs 和支持独立技能包的 TickstageSkill。仅安装 TickstageModel 时，仍可按上级说明独立展示模型。示例会对范围内的生存玩家造成魔法伤害，请在测试世界使用。

1. 按上级说明安装夜枭并接受资源包。确认 `/tmodel list` 包含 vesper。
2. 将 nightwatch 整个目录放入 plugins/TickstageSkill/packs/。将 mobs.yml 的 watch 条目并入 plugins/TickstageMobs/mobs.yml 的 mobs 下，保留原有模板。
3. 重启测试服，核对 `/tskill packs` 包含 nightwatch，`/tmobs validate` 无缺失依赖。
4. 在开阔处执行 `/tmobs spawn watch`，记下返回的生物 UUID。生存玩家站在约 7 格外。在控制台执行 `tmobs inspect <生物UUID>` 查看 attached、modelStatus、castResult 和 animations。
5. 检查准备阶段与释放阶段。准备持续 34 tick，首次成功释放后 cast 增加一次。另生成一只，在 PREPARING 时执行 `tmobs control <生物UUID> stun 100`，中断时不应播放本次 cast。最后执行 `tmobs remove <生物UUID>` 并检查展示实体数回到原值。

技能决定伤害和释放时刻。Mobs 观察施法结果后通知 Model 播放动画。这里的 cast 是释放后的表现，动画关键帧不参与伤害结算。不要将生物 UUID 当作模型实例 UUID。
