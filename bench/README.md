# 1.21.11 动画接收测试

仅用于独立、绑定回环且没有其他玩家的测试服。客户端使用 Python 3.11 标准库，通过 127.0.0.1:25987 接入协议 774，控制台从同目录的 commands 命名管道读取。使用旁观模式、离线登录、允许多连接、视距至少 5、压缩阈值 256、assume-pack-loaded 开启。不要把这些设置应用到对外服务。

1. 复制已编译的夜枭目录到独立测试服。运行 `python3 fixture.py plugins/TickstageModel/compiled/models.json`，这会修改副本。stress64 是 8 条各 8 节的骨链，所有部件都在每刻平移、旋转和缩放。
2. 服务器启动后强加载原点区块。依次在 x 为 0.5、2.5、4.5、6.5 和 z 为 0.5、2.5 的八个交点执行 `tmodel spawn stress64 world <x> 100 <z>`。
3. 在服务器工作目录运行 `python3 clients.py 48 mixed`，或 `python3 clients.py 8 mixed --mbps 4 --seconds 15`。near 全员靠近，mixed 按 1:1:2 分布在 8、40、55 格附近。使用其他模型数量时设置 --parts 为模型数量乘 64。测后关闭独立测试服。

hz 统计完整的 64 部件动画包组抵达率，间隔单位为毫秒。mbps 是组内 TCP 应用数据总量，包含其他游戏消息。drift_ms 是首尾世界时间包的接收时间差减去游戏刻数乘 50 ms，受 TPS 波动影响。接收限速仅模拟客户端读取不足。回环未模拟真实公网抖动、丢包和 GPU 渲染。此探针不适用于会省略静止骨骼的普通模型。

## 移动和多层动画

在隔离服将 8 个摆件替换为同位置的 8 个无 AI、无重力、标有 ts_bench 的牛，通过 `tmodel attach stress64 <牛UUID>` 绑定。每个实例分别执行 `tmodel play <实例UUID> idle loop 1 6` 和 `tmodel play <实例UUID> idle loop 2 10 link8`。基础 idle、全身叠加和子树叠加共用同一段合成动画。预热期间完成淡入，测量期间保持循环。

在测试时每 50 毫秒向控制台写入一次 `execute as @e[tag=ts_bench] at @s run tp @s ~ ~ ~ ~3 0`，持续覆盖预热和测量。该负载测量根旋转触发的传送包，不包含寻路。motion_packets 统计虚拟部件的转向、相对移动和绝对传送包。使用 `python3 clients.py 48 mixed --mbps 4 --seconds 15` 测限速，使用 `python3 clients.py 64 near --seconds 15` 测不限制读取的集中场景。每组检查连接数、每人 512 个部件、完整帧、世界时间漂移和 MSPT。不要将协议客户端当成渲染客户端。
