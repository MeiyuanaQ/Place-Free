# Free placement

**English** | [简体中文版位于底部 ↓](#中文版)

**Free placement** is a Minecraft NeoForge 1.21.1 mod that frees blocks and items from the vanilla grid, letting you place them in the world with adjustable position, rotation, and overall scale. It works in both survival and creative mode and supports dedicated server synchronization.

Placements come in two kinds: **block placements** and **item placements**. Both share the 3D adjustment handles and outline restoration mechanics, but differ in placement cost, retrieval, and interaction rules.

## Quick start

The default key bindings are used below; "Free placement" and "Toggle block/item form" can be rebound in the game's Controls settings.

| Action | Default key |
|---|---|
| Enter free placement, showing the placement preview and nearby outlines | Hold Left Alt; release to exit |
| Place the main-hand item | Alt + Right Click |
| Toggle a BlockItem between block/item form | Alt + X while in free placement |
| Select a placement, show/hide adjustment handles | Aim at a placement and Alt + Left Click |
| Adjust position, rotation, or scale | Left-drag the corresponding handle; or scroll while hovering a handle |
| Fine / coarse adjustment | Hold Sneak / Sprint |
| Break a block placement or retrieve an item placement | Left Click, no Alt needed |
| Retrieve one from an item placement | Right Click |
| Refill items, or retrieve half | Sneak + Right Click |
| Toggle a door, trapdoor, or fence gate placement | Right Click, no Alt needed |
| Restore a placement from an outline | Hold a matching item and Alt + Right Click the outline |
| Delete an outline | Alt + Sneak + Left Click the outline |

BlockItems use **block form** by default; form toggles persist across client restarts. Non-BlockItems always use **item form**.

## Block placements

- In survival mode, each placement consumes one block item; after placing, you can precisely adjust position, rotation, and overall scale.
- Left-click breaking follows the original block's hardness, tool, and drop rules, and creative mode breaks instantly. Broken placements can be re-placed from their outline.
- Block placements do not perform real block functions by default. For example, crafting tables do not open the crafting UI, redstone components do not form redstone circuits, and containers do not act as interactive containers.
- **Doors, trapdoors, and fence gates are exceptions**: while placed as block placements, they can still be toggled with Right Click.

## Item placements

Any item can be placed in the world as a model, including BlockItems switched to item form.

- By default, the **entire actual stack size** in the current main-hand slot is placed; survival mode consumes those items. Newly placed item placements default to 0.5× overall scale.
- The count is stored in the placement; the appearance is still a single item model and does not duplicate models with the count.
- **Left Click** retrieves the item directly into your inventory; if the inventory can only hold part of it, the remainder stays in the original placement, and nothing is retrieved if there is no available space.
- **Right Click** retrieves one.
- **Sneak + Right Click** prioritizes refilling the placement with the held item if you are holding the same item and the placement is not full; otherwise it retrieves half the current count, rounded down, with at least one.

So item placements work both as decoration and as precisely retrievable storage points distributed around the world.

## Outlines: keep the position, restore anytime

When an item placement is emptied or a block placement is broken, it leaves an **outline** at its final position. An outline records the placement's type, position, rotation, scale, and block state, but **not the item count**.

Outlines persist and are shown only in free placement mode near your aim position. Hold a matching item and press **Alt + Right Click** to restore it with the recorded transform:

- Item outlines use the **entire actual stack size** in the current main-hand slot.
- Block outlines consume one matching block item.
- The form recorded in the outline takes priority over the current block/item form toggle.

This way you only need to adjust a placement precisely once, then can repeatedly take it away and put it back. When an outline is no longer needed, press **Alt + Sneak + Left Click** on it to delete it.

## Adjustment handles and precision

Aim at a placement and press **Alt + Left Click** to select it and show the 3D handles. The handles provide three-axis and planar movement, three-axis rotation, and uniform overall scaling; dragging shows a continuous preview, and committing snaps according to the steps in the table below. You can also scroll while hovering over a specific handle to adjust it step by step.

| Adjustment | Normal | Sneak held | Sprint held |
|---|---:|---:|---:|
| Position | 1/16 block | 1/64 block | 1 block |
| Rotation | 7.5° | 1° | 90° |
| Overall scale | 0.25× | 0.05× | 0.25× |

- Block placement scale range: **0.25–1.5×**.
- Item placement scale range: **0.25–2.0×**.
- When Sneak and Sprint are held together, Sneak's fine steps take priority.
- While handles are shown, the selected placement is selection-protected; press **Alt + Left Click** again to hide the handles, after which it can be broken or retrieved normally.

## Environment and multiplayer

- Minecraft: **1.21.1**
- NeoForge: **21.1.268 or newer**
- Java: **21**
- No other required dependencies.

Install by placing the mod JAR in the `mods` directory. For dedicated server multiplayer, both client and server need the mod installed with matching mod versions. Placing, retrieving, breaking, and adjusting are validated by the server; placements and outlines are saved and synced with chunks.

Free placement is not available in Adventure or Spectator mode.

## Feedback and feature requests

You can report issues or suggest features in the CurseForge project page comments, or submit an Issue on GitHub:

- [GitHub Issues · MeiyuanaQ/Place-Free](https://github.com/MeiyuanaQ/Place-Free/issues)

When reporting a problem, please include full reproduction steps, Minecraft and mod versions, and relevant logs or crash reports so it can be reproduced and fixed.

## Building

After installing Java 21, run in the project root:

```bash
./gradlew build
```

The build also runs unit tests; the mod JAR is in `build/libs/`. CI runs builds and tests on every push and Pull Request.

## Development notes

Kimi K3.1 Pro and Qwen4-Max were used to assist during development of this project.

## License

This project is licensed under MIT, see [LICENSE](LICENSE).

- It includes a minimal subset derived from diegesis (MIT); the full license text is at `src/main/resources/META-INF/licenses/diegesis.txt` and is distributed with the release JAR.
- NeoForged MDK template files retain their original license, see [TEMPLATE_LICENSE.txt](TEMPLATE_LICENSE.txt).

---

<a id="中文版"></a>

# Free placement（中文版）

**Free placement** 是一个 Minecraft NeoForge 1.21.1 自由放置模组：让方块与物品脱离原版网格，以可调整的位置、旋转和整体缩放放置在世界中。模组可在生存与创造模式使用，并支持专用服务器同步。

放置物分为**方块放置物**与**物品放置物**。两者共用三维调整手柄和轮廓复原机制，但放置消耗、取回方式与交互规则不同。

## 快速上手

下文使用默认键位；“自由放置”和“切换方块/物品形态”键可在游戏的控制设置中改绑。

| 操作 | 默认按键 |
|---|---|
| 进入自由放置，显示放置预览与附近轮廓 | 按住左 Alt，松开退出 |
| 放置主手物品 | Alt＋右键 |
| 切换 BlockItem 的方块/物品形态 | 自由放置时按 Alt＋X |
| 选中放置物，显示或隐藏调整手柄 | Alt＋左键瞄准放置物 |
| 调整位置、旋转或缩放 | 左键拖拽对应手柄；也可用滚轮调整悬停的手柄 |
| 精细调整 / 粗调 | 按住潜行键 / 疾跑键 |
| 破坏方块放置物，或取回物品放置物 | 左键，无需按住 Alt |
| 从物品放置物取回一个 | 右键 |
| 补充物品，或取回一半 | 潜行＋右键 |
| 开关门、活板门或栅栏门放置物 | 右键，无需按住 Alt |
| 按轮廓复原放置物 | 手持匹配物品，Alt＋右键瞄准轮廓 |
| 删除一个轮廓 | Alt＋潜行＋左键瞄准轮廓 |

BlockItem 默认使用**方块形态**；形态切换会保留，并在重启客户端后继续生效。非 BlockItem 始终使用**物品形态**。

## 方块放置物

- 生存模式下，每次放置消耗一个方块物品；放置后可以精确调整位置、旋转与整体大小。
- 左键破坏遵循原方块的硬度、工具与掉落规则，创造模式下可立即破坏。破坏后还可通过轮廓重新放置。
- 方块放置物默认不会执行真实方块的功能。例如，工作台不会提供合成界面，红石元件不会组成红石电路，容器也不会作为可交互容器工作。
- **门、活板门和栅栏门是例外**：它们作为方块放置物时仍可通过右键切换开关状态。

## 物品放置物

任何物品都可以作为模型放置在世界中，包括切换为物品形态的 BlockItem。

- 默认放置主手当前槽位的**全部实际数量**，生存模式会消耗这些物品；新放置的物品放置物默认使用 0.5 倍整体缩放。
- 数量记录在放置物中，外观仍是同一个物品模型，不会随数量复制出多份模型。
- **左键**将物品直接取回背包；背包只能容纳一部分时，剩余数量留在原放置物中，完全没有可用容量时不会取走。
- **右键**取回一个。
- **潜行＋右键**在手持同类物品且放置物未满时，优先将手中物品补入放置物；否则取回当前数量的一半，向下取整且至少取回一个。

因此，物品放置物既能用于装饰，也能作为分布在世界各地、可精确取放的物品存储点。

## 轮廓：保留位置，随时复原

物品放置物被取空、方块放置物被破坏后，都会在最后的位置留下**轮廓**。轮廓记录放置物的类型、位置、旋转、缩放和方块状态，但**不记录物品数量**。

轮廓会持久保存，只会在自由放置模式下显示于瞄准位置附近的区域。手持匹配物品并按 **Alt＋右键**，即可按原变换复原：

- 物品轮廓使用主手当前槽位的全部实际数量。
- 方块轮廓消耗一个对应方块物品。
- 轮廓记录的形态优先于当前的方块/物品形态开关。

这样只需精确调整一次，之后便可反复取走和放回原位。不再需要某个轮廓时，按 **Alt＋潜行＋左键**即可将其删除。

## 调整手柄与精度

对准放置物按 **Alt＋左键**即可选中并显示三维手柄。手柄提供三轴与平面移动、三轴旋转，以及整体等比缩放；拖拽时会显示连续预览，提交时按下表吸附到对应步进。将准星悬停在具体手柄上滚动滚轮，也可逐档调整。

| 调整类型 | 普通 | 按住潜行 | 按住疾跑 |
|---|---:|---:|---:|
| 位置 | 1/16 格 | 1/64 格 | 1 格 |
| 旋转 | 7.5° | 1° | 90° |
| 整体缩放 | 0.25 倍 | 0.05 倍 | 0.25 倍 |

- 方块放置物的缩放范围为 **0.25～1.5 倍**。
- 物品放置物的缩放范围为 **0.25～2.0 倍**。
- 同时按住潜行与疾跑时，优先使用潜行的精细步进。
- 手柄显示时，已选中的放置物会受到选中保护；再次按 **Alt＋左键**隐藏手柄后，即可按普通方式破坏或取回。

## 环境与联机

- Minecraft：**1.21.1**
- NeoForge：**21.1.268 或更高版本**
- Java：**21**
- 无其他必需前置模组。

安装时将模组 JAR 放入 `mods` 目录。专用服务器联机时，客户端与服务端均需安装本模组，并应保持两端模组版本一致。放置、取回、破坏与调整由服务端校验，放置物和轮廓随区块保存并同步。

冒险与旁观模式不能进行自由放置。

## 问题反馈与功能建议

可以在 CurseForge 项目页评论区反馈问题或提出建议，也可以通过 GitHub 提交 Issue：

- [GitHub Issues · MeiyuanaQ/Place-Free](https://github.com/MeiyuanaQ/Place-Free/issues)

反馈问题时，请尽量提供完整操作步骤、Minecraft 与模组版本，以及对应日志或崩溃报告，以便复现和修复。

## 构建

安装 Java 21 后，在项目根目录运行：

```bash
./gradlew build
```

构建会同时运行单元测试，模组 JAR 位于 `build/libs/`。CI 会在每次 push 和 Pull Request 时执行构建与测试。

## 开发说明

本项目在开发过程中使用了 Kimi K3.1 Pro 与 Qwen4-Max 辅助。

## 许可证

本项目采用 MIT 许可证，见 [LICENSE](LICENSE)。

- 包含派生自 diegesis（MIT）的最小子集，许可全文位于 `src/main/resources/META-INF/licenses/diegesis.txt`，随正式 JAR 分发。
- NeoForged MDK 模板文件沿用其原始许可，见 [TEMPLATE_LICENSE.txt](TEMPLATE_LICENSE.txt)。

