# GraalVM for JDK 25 原生镜像最小 POC 方案

> 目标：验证 `banckend` 的装箱 jar 能否用 GraalVM Native Image 编译成**单个原生 `.exe`**，
> 运行时完全不依赖 JVM，且装箱结果与现有 JVM 版逐行一致。
> 本文只记录 POC 的执行方案与判定标准，**尚未执行安装与编译**；POC 通过后再接入 Tauri。

---

## 1. 为什么要做这个 POC

当前 Windows 链路是 `Tauri → 3dbinpacking.bat → 系统 JAVA_HOME / 硬编码 JDK21 → 3dbinpacking.jar`，
换到没有 Java 的电脑上必然失败。

仓库里已有 `banckend/scripts/build-dist.sh`（jlink 自带精简 JRE，约 27MB），可立即解决「用户机不用装 Java」；
但它**仍带 JVM**，且需要按 OS + 架构分平台分发 `runtime/`。

GraalVM Native Image 是 AOT 编译：把 Java 字节码在构建机上静态分析并编译成目标平台的原生可执行文件。
产物是一个 `.exe`（预计 15~25MB），无 JVM、无 `java.exe`、无 bat 黑窗口、启动几十毫秒。
POC 的目的就是**在改动任何业务代码之前**，先确认这个 jar 能不能编过、结果对不对。

---

## 2. 现状勘察结论（已核实）

| 项目 | 结论 |
| --- | --- |
| 业务代码规模 | `banckend/src/main/java` 共 1100 行、14 个类，核心为 `org/bp/pack/Mode1Packer.java`（284 行） |
| 算法依赖 | `com.github.skjolber.3d-bin-container-packing:core:5.2.2`（LAFF 逐层填充 + 6 向旋转） |
| 现有 jar | `3dbinpacking-windows-x64/lib/3dbinpacking.jar`，12.7MB，shaded jar，6344 个条目 |
| 反射 / 动态代理 | 业务代码**无** `Class.forName`、`java.lang.reflect`、`ServiceLoader`、Jackson/Gson |
| 反射 / 资源加载 | 仅 `CsvLoader.java:53` 一处 `CsvLoader.class.getResourceAsStream(path)`（服务 `--case` 读 classpath CSV） |
| **主要风险点** | shaded jar 内含 **Eclipse Collections**，有数百个 `META-INF/services/org.eclipse.collections.api.factory.*` 文件，靠 `ServiceLoader` 动态装配工厂；另有 `case01/*.csv`、`template/*.csv` classpath 资源 |
| 本机工具链 | 已安装 Visual Studio C++ Build Tools，Windows 上 `native-image` 所需的 MSVC 链接器已具备 |
| 黄金基准 | `outexample/result.csv`：96 件、利用率 76.46%；`outexample/packing-removed.csv`：2 件 CO5 |

**判断**：算法本身是纯计算，Native Image 的吞吐劣势无影响；成败关键在 Eclipse Collections 的
`ServiceLoader` 可达性元数据能否被 tracing agent 完整采集。

---

## 3. 发行版与许可选择

| 发行版 | 许可 | 平台 | 是否采用 |
| --- | --- | --- | --- |
| **Oracle GraalVM for JDK 25** | GFTC：允许商业与生产使用、允许免费再分发（不得收费） | Linux x64/AArch64、Windows x64、macOS AArch64 | **采用**（当前 LTS，双平台都能构建） |
| Oracle GraalVM for JDK 21 | GFTC 免费更新已于 2026-09 结束，之后转 OTN 付费 | 同上 | 不采用 |
| Mandrel 25.0 | GPL + Classpath Exception | 仅 Linux x64，不出 `.exe`，不支持 macOS | 仅可用于 Linux CI，覆盖不了本机 Windows |
| GraalVM Community Edition 25 | GPL + Classpath Exception | 需源码自行构建 | 不作为首选 |

说明：Oracle GraalVM 将 Native Image 标注为 *optional early adopter technology*，虽已广泛用于生产，
但不是 Java 平台的一致性实现，因此**必须以结果 CSV 逐行比对作为验收硬标准**。

---

## 4. 环境准备

### 4.1 安装 GraalVM for JDK 25

1. 从 Oracle Java 下载页（`https://www.oracle.com/java/technologies/downloads/`）选择
   **GraalVM for JDK 25 → Windows x64 → ZIP**，解压到例如 `C:\Dev\graalvm-jdk-25-windows-x64`。
2. 设置环境变量（不要覆盖已有 JDK 21 的全局配置，仅在 POC 终端会话内临时切换）：

   ```bash
   export GRAALVM_HOME="/c/Dev/graalvm-jdk-25-windows-x64"
   export PATH="$GRAALVM_HOME/bin:$PATH"
   export JAVA_HOME="$GRAALVM_HOME"
   ```

3. 验证：

   ```bash
   java -version          # 应为 GraalVM 25.x
   native-image --version # 应输出 GraalVM 25.x / Mandrel 无关
   ```

### 4.2 确认 MSVC 工具链

`native-image` 在 Windows 上调用 MSVC 链接生成 `.exe`。若已装 VS Build Tools，可用
「x64 Native Tools Command Prompt for VS」打开终端，或先执行 `vcvars64.bat`：

```bash
# 找到 vcvars64.bat 后在同一个 cmd 中执行，再回到 Git Bash 继承环境变量
"C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat"
```

若直接运行 `native-image` 报 `Unable to find Microsoft Visual C++`，即为未初始化 MSVC 环境。

### 4.3 构建可执行 shaded jar

```bash
cd C:/Projects/StowPilot/banckend
mvn -B -DskipTests package
# 产出 target/3dbinpacking-1.0-SNAPSHOT.jar
```

---

## 5. 最小 POC 执行步骤

### S1 · 基线复现（必须先做）

用普通 JVM 跑一次，确认输入、输出与黄金基准一致，排除环境差异：

```bash
cd C:/Projects/StowPilot/banckend
java -jar target/3dbinpacking-1.0-SNAPSHOT.jar \
  --input src/main/resources/case01 \
  --output /tmp/poc-jvm-result.csv
diff -u /tmp/poc-jvm-result.csv ../../outexample/result.csv
```

预期：**无差异**，96 行数据，退出码 0，`packing-removed.csv` 2 行。

### S2 · 裸编译试探（可选，用于确认风险点）

```bash
native-image --no-fallback \
  -jar target/3dbinpacking-1.0-SNAPSHOT.jar \
  -o /tmp/poc-native-bare.exe
```

预期之一：
- 构建失败 → 记录报错，直接进入 S3；
- 构建成功但运行时报 `ServiceConfigurationError` / `MissingResource` → **正好印证 Eclipse Collections 的 ServiceLoader 坑**，进入 S3；
- 构建成功且结果一致 → 直接跳到 S5。

`--no-fallback` 必须带：禁止静默退回 JVM 启动器，保证编出来的是真原生程序。

### S3 · tracing agent 采集可达性元数据

用 agent 跑 jar 的真实路径，覆盖所有动态特性：

```bash
cd C:/Projects/StowPilot/banckend
java -agentlib:native-image-agent=config-output-dir=native-config \
  -jar target/3dbinpacking-1.0-SNAPSHOT.jar \
  --input src/main/resources/case01 \
  --output /tmp/poc-agent-result.csv
```

为了让配置更完整，再补跑一次 `--case` 路径（会触发 `getResourceAsStream`），用 `config-merge-dir` 合并：

```bash
java -agentlib:native-image-agent=config-merge-dir=native-config \
  -jar target/3dbinpacking-1.0-SNAPSHOT.jar \
  --case case01 \
  --output /tmp/poc-agent-case-result.csv
```

检查 `native-config/` 下应生成 `jni-config.json`、`reflect-config.json`、`resource-config.json`、
`serialization-config.json`、`proxy-config.json` 中的若干项；其中 `resource-config.json` 应包含
`META-INF/services/.*` 与 `case01/.*`。

### S4 · 带配置编译原生镜像

```bash
native-image --no-fallback \
  -H:ConfigurationFileDirectories=native-config \
  --include-resources=case01/.*,template/.*,META-INF/services/.* \
  -jar target/3dbinpacking-1.0-SNAPSHOT.jar \
  -o /tmp/poc-native.exe
```

若报缺失注册错误，加诊断参数重编并运行：

```bash
native-image --no-fallback \
  --exact-reachability-metadata \
  -H:ConfigurationFileDirectories=native-config \
  --include-resources=case01/.*,template/.*,META-INF/services/.* \
  -jar target/3dbinpacking-1.0-SNAPSHOT.jar \
  -o /tmp/poc-native.exe

/tmp/poc-native.exe -XX:MissingRegistrationReportingMode=Warn \
  --input src/main/resources/case01 --output /tmp/poc-native-result.csv
```

按警告补 `native-config/reflect-config.json` / `resource-config.json` 后重复 S4。
**不建议**全局加 `--initialize-at-build-time`：可能把运行时状态固化进镜像，导致结果偏差。

### S5 · 回归验收

```bash
/tmp/poc-native.exe --input src/main/resources/case01 --output /tmp/poc-native-result.csv
diff -u /tmp/poc-jvm-result.csv /tmp/poc-native-result.csv
```

记录以下指标：

| 验收项 | 通过标准 |
| --- | --- |
| 结果 CSV 逐行比对 | 与 JVM 基线 **0 差异**（96 行、坐标/旋转后尺寸/利用率 76.46% 全一致） |
| 移出清单 | `packing-removed.csv` 2 行 CO5，与 `outexample/packing-removed.csv` 一致 |
| 退出码 | 正常 0；全放不下时 2；输入错误 1 |
| 无 JVM 依赖 | 在**未安装 Java / PATH 中无 java** 的终端或干净环境中可独立运行 |
| 产物形态 | 单个 `.exe`，`file` / 属性确认是原生 PE 可执行文件，非 jar 启动器 |
| 启动耗时 | 明显低于 JVM 冷启动（参考值 < 100ms） |
| 体积 | 记录实际大小（预期 15~25MB） |

---

## 6. 常见失败与排查

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| `Unable to find Microsoft Visual C++` | 未初始化 MSVC 环境 | 用 x64 Native Tools Command Prompt 或先跑 `vcvars64.bat` |
| `ServiceConfigurationError: ... Factory` | Eclipse Collections 的 `META-INF/services` 未被识别 | S3 重采配置；确认 `--include-resources=META-INF/services/.*` 和 `resource-config.json` |
| 运行时找不到 `case01/Container.csv` | classpath 资源未打包进镜像 | `--include-resources=case01/.*,template/.*` |
| `native-image` 构建 OOM | 分析阶段峰值内存约 2GB+ | 关闭其他大内存程序，或设置 `JAVA_TOOL_OPTIONS="-Xmx4g"` |
| `--no-fallback` 下构建直接失败 | 存在无法静态分析的动态特性 | 按报错补元数据；不要用去掉 `--no-fallback` 的方式绕过 |
| 结果 CSV 与 JVM 版有细微差异 | 构建期初始化了运行时状态 / 随机数或排序依赖 | 去掉 `--initialize-at-build-time`，核对采集时使用同一份 case01 |
| 误用 GraalVM for JDK 21 | 2026-09 后免费更新终止 | 改用 JDK 25 |

---

## 7. POC 通过后的接入清单（本次不做）

只有 S5 全部通过，才进入 Tauri 接入：

1. 把 `poc-native.exe` 放到 `3dbinpacking-windows-x64/bin/3dbinpacking.exe`；
2. `src-tauri/src/lib.rs` 的 `find_packing_launcher` 中，Windows 分支相对路径改为
   `Path::new("3dbinpacking-windows-x64").join("bin").join("3dbinpacking.exe")`；
3. `src-tauri/tauri.conf.json` 的 `bundle.resources` 恢复并仅包含该 exe（不再包含 `runtime/` 与 jar）；
4. 删除 `3dbinpacking-windows-x64/bin/3dbinpacking.bat` 与 `lib/3dbinpacking.jar` 的分发依赖，
   同步调整 `.gitignore`；
5. macOS 侧需在 Apple Silicon 机器上用 GraalVM for JDK 25 单独编一份原生二进制，不能跨平台复用；
6. 在 Tauri 窗口实测「生成装箱方案」→ 3D 展示 → 导出 `result.csv` 全链路。

---

## 8. 决策分支

```text
S1 基线一致
   ├─ S5 原生结果 0 差异  → 接入 Tauri（第 7 节）
   ├─ 1~2 轮元数据补齐后通过 → 接入 Tauri，并把 native-config/ 纳入版本库与构建脚本
   └─ ServiceLoader 反复失败 / 结果无法对齐 → 放弃 GraalVM
                                              ├─ 保底：启用 scripts/build-dist.sh 的 jlink 方案（A）
                                              └─ 长期：Rust 重写 LAFF 核心（C），以 outexample/result.csv 为黄金回归
```

投入预估：环境 + S1~S5 约半天到 1 天（主要耗时在首次 AOT 编译与元数据调试）。
若超过 2 轮补元数据仍不能通过，建议及时止损转 Rust，避免在 AOT 配置上持续消耗。
