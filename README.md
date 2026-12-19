# placefree

Minecraft NeoForge 1.21.1 自由放置模组：让方块与物品脱离网格放置，支持平移、旋转、缩放等变换，可在生存模式使用，并支持专用服务器同步。

## 环境要求

- Minecraft 1.21.1
- NeoForge 21.1.268
- Java 21

## 构建

```bash
./gradlew build
```

产物位于 `build/libs/`。

## 测试

- 单元测试随构建运行：`./gradlew build`
- CI（`.github/workflows/build.yml`）在每次 push / PR 时构建并运行单元测试。

## 许可证

本项目采用 MIT 许可证，见 [LICENSE](LICENSE)。

- 包含派生自 diegesis（MIT）的最小子集，许可全文位于 `src/main/resources/META-INF/licenses/diegesis.txt`，随正式 JAR 分发。
- NeoForged MDK 模板文件沿用其原始许可，见 `TEMPLATE_LICENSE.txt`。
