# 3D 装箱（3D Bin Packing）

基于 [skjolber/3d-bin-container-packing](https://github.com/skjolber/3d-bin-container-packing) `core 5.2.2`
的装填程序，读取 case 目录下的 `Container.csv`（可用容器）与 `CargoOrder.csv`（待装货物），
按「模式1：只用 1 个容器、最大化容器利用率」输出装填方案，装不下时按两种移出策略给出部分装填方案。

## 输入

case 目录需要两个文件（UTF-8 CSV，第一行为表头）：

`Container.csv`

| 列 | 类型 | 说明 |
| --- | --- | --- |
| Code | string | 容器编码（主键） |
| Length / Width / Height | int（cm） | 容器内尺寸 |

`CargoOrder.csv`

| 列 | 类型 | 说明 |
| --- | --- | --- |
| Code | string | 货物编码（主键） |
| Length / Width / Height | int（cm） | 单件货物尺寸 |
| Count | int | 数量 |

尺寸按厘米的整数处理：`60.0` 这类整数值可以接受，`60.5` 会报错。
表头名称大小写不敏感，列顺序不限；编码重复、缺列、非正数都会给出带行号的错误信息。

## 运行

```bash
mvn package
java -jar target/3dbinpacking-1.0-SNAPSHOT.jar
```

默认读取 classpath 中的 `src/main/resources/case01`，结果写到 `target/packing-result.csv`：

```text
用法: 3dbinpacking [选项]
      java -jar 3dbinpacking.jar [选项]

选项:
  --input <目录>   Container.csv 与 CargoOrder.csv 所在目录
  --case <名称>    classpath 下的用例目录名，默认 case01
  --output <文件>  结果 CSV 路径，默认 target/packing-result.csv
  --help, -h       显示本帮助

模式1：只使用 1 个容器。
  1. 优先装下全部货物，并选利用率最高的型号；
  2. 装不下时分别尝试「大件优先」「小件优先」两种移出方案，
     每种方案依次移出 1、2、… 件，第一次装得下即停，
     取利用率更高的方案；
  3. 跨型号按「装入件数多 → 利用率高」评优。

有移出时额外写出 packing-removed.csv（与结果文件同目录）。
退出码：0 = 已产出装填方案（可能含移出）；2 = 一件都放不下。
```

退出码：`0` 已产出装填方案（可能含移出），`1` 输入/读写错误，
`2` 所有型号连一件货物都放不下。

## 模式1：单容器，最大化利用率

只使用 **1 个**容器：

1. 对每个候选容器型号单独试装（容器数量上限 1）；
2. 全部货物都装得下 → 该型号直接得到满装方案，优中选优时比较利用率；
3. 装不下 → 分别尝试两种**移出方案**，每种方案按顺序移出第 1、2、… 件，
   第一次能装下剩余货物即停止：
   - 方案一 `LARGEST_FIRST`（大件优先）：按单件体积从大到小移出；
   - 方案二 `SMALLEST_FIRST`（小件优先）：按单件体积从小到大移出。

   同一型号内两种方案都有解时，取**利用率更高**者；利用率相同取**件数更多**者。
4. 跨型号评优顺序：**装入件数多** → **利用率高** → 容器容积小 → 堆高低 → CSV 中的先后顺序。
   因此多装一件的型号，永远胜过利用率虚高但装得少的型号。

装填算法使用 **LAFF（Largest Area Fit First）**：逐层填充、优先铺满当前层，堆得比 Plain 更扁。
允许货物 **3D 旋转**（6 种朝向），每个 placement 的 `Length/Width/Height` 是旋转后的实际边长。

只有连一件货物都放不下时（所有型号都失败），程序才以退出码 `2` 结束，
并列出超尺寸货物；否则即使有移出，也以退出码 `0` 结束，并在控制台注明移出了几件。

### case01 的现状

`case01` 现有 5 种货物、共 98 件（总体积 62,502,500 cm³），单个容器装不下，
程序会给出部分装填方案：

| 型号 | 装入 | 移出 | 方案 | 利用率 | 堆高 |
| --- | --- | --- | --- | --- | --- |
| CC1 | 80/98 | 18 | 大件优先 | 78.60% | 254 cm |
| CC2 | 96/98 | 2 | 大件优先 | 76.46% | 254 cm |
| CC3 | 96/98 | 2 | 大件优先 | 68.29% | 284 cm |

按「件数优先」选中 CC2：装入 96 件、移出 2 件 CO5，利用率 76.46%。

## 输出

### 控制台

```text
== 模式1：单容器装填，最大化容器利用率 ==
输入：容器 3 个型号 / 货物 5 种共 98 件 / 货物总体积 62,502,500 cm³（尺寸单位 cm）

候选容器试装结果：
  #  Container    尺寸(cm)                装填     移出  方案       利用率     堆高
   1  CC1          606 x 244 x 259         80/98     18  大件优先        78.60%    254
   2  CC2          1219 x 244 x 259        96/98      2  大件优先        76.46%    254
   3  CC3          1219 x 244 x 290        96/98      2  大件优先        68.29%    284

选中容器：CC2（1219 x 244 x 259 cm，容积 77,035,924 cm³）
利用率：76.46%（货物 58,902,500 / 容器 77,035,924 cm³），堆高 254 cm
装填件数：96/98，未装入 2 件
部分装填：按「大件优先」移出 2 件货物
移出明细：
   #  Cargo          L    W    H         体积(cm³)
   1  CO5           150  100  120      1,800,000
   2  CO5           150  100  120      1,800,000

装填明细（原点为容器一角，单位 cm）：
   #  Cargo          X    Y    Z      L    W    H
   1  CO5             0    0    0   150  120  100
   …
```

### 装填结果 CSV

`target/packing-result.csv`，一行一件已装货物，容器信息重复在每一行，可直接用 Excel 打开：

| 列 | 说明 |
| --- | --- |
| No | 序号（1 起，按装填顺序） |
| ContainerCode / ContainerLength / ContainerWidth / ContainerHeight | 选中容器编码与尺寸 |
| UtilizationPercent | 该容器的体积利用率（%） |
| CargoCode | 货物编码 |
| X / Y / Z | 货物摆放位置：其最小角点在容器坐标系中的坐标 |
| Length / Width / Height | 该件货物旋转后的实际边长 |

坐标原点为容器一角，`X + Length`、`Y + Width`、`Z + Height` 不超过容器对应边长。

case01 结果的前几行：

```csv
No,ContainerCode,ContainerLength,ContainerWidth,ContainerHeight,UtilizationPercent,CargoCode,X,Y,Z,Length,Width,Height
1,CC2,1219,244,259,76.46,CO5,0,0,0,150,120,100
2,CC2,1219,244,259,76.46,CO5,0,120,0,150,120,100
3,CC2,1219,244,259,76.46,CO5,150,0,0,150,120,100
```

### 移出清单 CSV

确有移出时，与结果文件同目录写出 `packing-removed.csv`（可用 `--output` 改变主结果路径，
移出清单始终是同目录下的 `packing-removed.csv`）。移出时保留货物的原始姿态：

| 列 | 说明 |
| --- | --- |
| No | 序号 |
| CargoCode | 被移出货物编码 |
| Length / Width / Height | 货物原始尺寸 |
| Volume | 单件体积（cm³） |
| Strategy | 采用的移出方案：`LARGEST_FIRST` / `SMALLEST_FIRST` |

case01 的移出清单：

```csv
No,CargoCode,Length,Width,Height,Volume,Strategy
1,CO5,150,100,120,1800000,LARGEST_FIRST
2,CO5,150,100,120,1800000,LARGEST_FIRST
```

## 代码结构

```text
org.bp
├── Main                     入口与命令行参数
├── model
│   ├── ContainerSpec        容器规格（不可变 record）
│   └── CargoSpec            货物规格（不可变 record）
├── io
│   ├── InputData            一次装填的输入
│   └── CsvLoader            CSV 读取、校验与错误定位
├── pack
│   ├── PlacedBox            一件货物的最终姿态与坐标
│   ├── RemovedCargo         一件被移出的货物
│   ├── RemovalStrategy      移出顺序（大件优先 / 小件优先）
│   ├── ContainerEvaluation  单个容器型号的试装结果
│   ├── PackingPlan          模式1 的最终方案
│   └── Mode1Packer          模式1：逐型号试装 + 移出方案 + 选优
└── report
    ├── ConsoleReport        控制台摘要
    └── CsvReportWriter      装填结果与移出清单的 CSV 输出
```

构建与调用脚本：`scripts/build-dist.sh`（jlink 打包）、`examples/node/pack.mjs`（Node 调用示例）。

## 测试

```bash
mvn test
```

覆盖：CSV 读取与校验错误、模式1 选优结果、两种移出方案的取舍、件数优先于利用率、
放置不越界且姿态合法、CSV 表头/行数/序号、移出清单内容。

## 无 Java 环境部署（jlink）

目标机没有安装 JDK 时，用 `jlink` 把精简 JRE 和 jar 打成一个独立目录：

```bash
scripts/build-dist.sh
```

脚本会先执行 `mvn package`，然后生成：

```text
dist/3dbinpacking-<os>-<arch>/
├── bin/3dbinpacking          # Unix 启动器（Windows 为 3dbinpacking.bat）
├── lib/3dbinpacking.jar
├── runtime/                  # jlink 精简 JRE，约 27MB
└── README.txt
```

同时生成 `dist/3dbinpacking-<os>-<arch>.tar.gz`（约 25MB）。目标机解压后直接运行，
不需要 `java` 在 PATH 上：

```bash
cd 3dbinpacking-<os>-<arch>
./bin/3dbinpacking --input /path/to/case01 --output ./packing-result.csv
```

Node.js 中通过 `child_process.spawn` 调用打包产物，示例见
[`examples/node/pack.mjs`](examples/node/pack.mjs)：

```bash
node examples/node/pack.mjs ./case01 ./packing-result.csv
```

```js
import { pack } from './examples/node/pack.mjs';

const { code, stdout, stderr } = await pack('./case01', './packing-result.csv');
```

`code` 为 `0` 表示已产出方案（可能含移出），`1` 表示输入/读写错误，
`2` 表示一件都放不下。

注意：

- jlink 产物与构建平台绑定（OS + CPU 架构）。macOS 上构建的不能直接拿到
  Linux/Windows 用，需要在对应平台各构建一份；Linux 可放在 Docker 构建阶段完成。
- 脚本默认从 `JAVA_HOME` 或 macOS 的 `/usr/libexec/java_home -v 17` 查找 JDK 17+，
  也可以显式指定：

  ```bash
  JAVA_HOME=/path/to/jdk17 scripts/build-dist.sh
  ```

- 受限环境需要指定 Maven 本地仓库或离线构建时，可通过 `MVN_ARGS` 传入：

  ```bash
  MVN_ARGS="-Dmaven.repo.local=/tmp/m2local -o" scripts/build-dist.sh
  ```

- `stdout` 只是控制台日志；结构化结果请读 `--output` 指定的 CSV（固定 UTF-8）。
- 并发调用时为每次调用使用不同的输出目录：`packing-removed.csv` 固定写在结果文件同目录，
  多个调用共用目录会互相覆盖。
- `dist/` 已在 `.gitignore` 中，构建产物不要提交。

## 常见问题

**IDEA 报 `程序包 com.github.skjolber.packing.api 不存在`**

这是 IDEA 用的本地仓库 `~/.m2/repository` 里没有下载到依赖，而不是代码问题。若机器上有
HTTP 代理拦截 Maven Central（表现为下载 403、仓库里只剩 `*.lastUpdated` 文件），按下面处理：

1. IDEA 右侧 Maven 面板点 **Reload All Maven Projects**（或右键 `pom.xml` → Maven → Reload project）。
2. 仍然失败时，在终端里绕过代理先把依赖拉到本地仓库，再回 IDEA 重新加载：

```bash
find ~/.m2/repository -name '*.lastUpdated' -delete
MAVEN_OPTS="-Dhttps.proxyHost= -Dhttp.proxyHost= -DsocksProxyHost= \
  -Dhttps.proxyPort=0 -Dhttp.proxyPort=0" mvn -B dependency:go-offline
```

依赖装好后，`mvn test` / `mvn package` 与 IDEA 编译都可以离线进行。
