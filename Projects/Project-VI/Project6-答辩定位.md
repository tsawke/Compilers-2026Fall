# Project 6 答辩定位表

[打开可搜索的源码页](Project6-答辩定位.html)　[打开 IRGenerator.java](src/main/java/impl/IRGenerator.java)　[公开样例](examples/sample.spl)

在编辑器里按 Ctrl+G 输入行号。用 Ctrl+F 时关闭正则表达式，复制表中带返回类型的搜索串可直接命中定义。每题按建议讲解顺序排，第一行先讲，后面按追问选用。

本表对应 2026-12-19 本地提交包内的 6,616 行版本。第 5.7～5.9 节都属于 advanceState，第 6.9 节属于 originalLoop，第 9.3 节属于 shortDot。

## 先找入口

| 题目 | 首先搜 | 定义行 | 现场指向 |
| --- | --- | ---: | --- |
| [01 整体架构](Project6-答辩定位.html#q1) | `public String generate(` | [136](src/main/java/impl/IRGenerator.java#L136) | 接收 Main.java 第 33 行传来的树，visit(tree) 开始分派。 |
| [02 矩阵快速幂](Project6-答辩定位.html#q2) | `private String advanceState(` | [3173](src/main/java/impl/IRGenerator.java#L3173) | 看循环条件、计数器和最后的加一，先确认递推结构。 |
| [03 正确性](Project6-答辩定位.html#q3) | `private String advanceState(` | [3173](src/main/java/impl/IRGenerator.java#L3173) | 任意一步无法推导安全的系数和范围，就退出这项优化。 |
| [04 向量化](Project6-答辩定位.html#q4) | `private List<LanePlan> vectorPlan(` | [2272](src/main/java/impl/IRGenerator.java#L2272) | 分析步长、下标和循环体，确定候选方案。 |
| [05 依赖与别名](Project6-答辩定位.html#q5) | `private boolean laneInput(` | [1795](src/main/java/impl/IRGenerator.java#L1795) | 同一数组先核对下标，固定列冲突另加保护。 |
| [06 硬件指令](Project6-答辩定位.html#q6) | `private boolean shortDot(` | [5608](src/main/java/impl/IRGenerator.java#L5608) | 确认两个紧凑数组使用同一个循环下标。 |
| [07 越界与尾部](Project6-答辩定位.html#q7) | `private void batchTest(` | [1629](src/main/java/impl/IRGenerator.java#L1629) | 用 起点 + 步长 × (批大小 − 1)，检查最后一项和必要的容量限制。 |
| [08 选择与分支](Project6-答辩定位.html#q8) | `public Void visitIfStatement(` | [1363](src/main/java/impl/IRGenerator.java#L1363) | 先试 select 和多分支分派，不适用时保留 if 的条件跳转。 |
| [09 读写与复用](Project6-答辩定位.html#q9) | `private void store(` | [660](src/main/java/impl/IRGenerator.java#L660) | 标量更新 blockValues 和 pending，共享地址立即写入并清除可能失效的记录。 |
| [10 B02 加速比](Project6-答辩定位.html#q10) | 无专属入口，示例 `private Void originalLoop(` | [4062](src/main/java/impl/IRGenerator.java#L4062) | 先说明编译器按程序结构选算法。B02 没有专属函数。 |

## 01 优化从哪里开始？

我们在遍历解析树、生成 LLVM 中间表示（Intermediate Representation，IR）时做优化。先登记全局信息，再进入函数。遇到 while 时，先试特殊算法，再安排批量计算和剩余迭代。

| Ctrl+F 搜定义 | 定义行 | 章节 | 指给老师看 | 这一段做什么 |
| --- | ---: | --- | --- | --- |
| `public String generate(` | [136](src/main/java/impl/IRGenerator.java#L136) | 1.4 | [152](Project6-答辩定位.html#q1-1) | 接收 Main.java 第 33 行传来的树，visit(tree) 开始分派。 |
| `public Void visitProgram(` | [170](src/main/java/impl/IRGenerator.java#L170) | 1.5 | [208–213](Project6-答辩定位.html#q1-2) | 登记类型和全局信息后，按源码顺序访问函数。 |
| `public Void visitFunctionDef(` | [405](src/main/java/impl/IRGenerator.java#L405) | 2.3 | [520–523](Project6-答辩定位.html#q1-3) | 普通函数体由 emitStatements 按顺序展开。 |
| `private void emitStatements(` | [748](src/main/java/impl/IRGenerator.java#L748) | 2.8 | [749–755](Project6-答辩定位.html#q1-4) | 逐条 visit，遇到终止指令就停。 |
| `public Void visitWhileStatement(` | [3625](src/main/java/impl/IRGenerator.java#L3625) | 6.4 | [3626–3631](Project6-答辩定位.html#q1-5) | 处理 while。没有现成扫描缓存时，调用 originalLoop。 |
| `private Void originalLoop(` | [4062](src/main/java/impl/IRGenerator.java#L4062) | 6.8 | [4064–4079](Project6-答辩定位.html#q1-6) | 指出特殊算法、提前计算和普通分批的选择顺序。 |

举例时直接搜 originalLoop。先指 4064 行的提前返回，再指 4070 行的 advanceState。前者可能处理完整个循环，后者还保留后续路径。

**是每种优化都跑一遍吗？** 只对匹配的结构生成相应代码。有些优化可以组合，有些会提前结束当前循环的生成。

## 02 如何识别递推并用快速幂推进？

把每轮更新写成“系数乘旧状态再加常数”。若下标项周期性重复，就把一整个周期合成一次变换。编译时算好连续平方，运行时按周期数的二进制位选用。

| Ctrl+F 搜定义 | 定义行 | 章节 | 指给老师看 | 这一段做什么 |
| --- | ---: | --- | --- | --- |
| `private String advanceState(` | [3173](src/main/java/impl/IRGenerator.java#L3173) | 5.6 | [3177–3183](Project6-答辩定位.html#q2-1) | 看循环条件、计数器和最后的加一，先确认递推结构。 |
| `private String advanceState(` | [3173](src/main/java/impl/IRGenerator.java#L3173) | 5.6 | [3213–3219](Project6-答辩定位.html#q2-2) | 从下标取模中取出周期。多个周期取最小公倍数。 |
| `private long[] affineRow(` | [3080](src/main/java/impl/IRGenerator.java#L3080) | 5.4 | [3080–3086](Project6-答辩定位.html#q2-3) | 提取系数、常数和上界，遇到无法证明的运算就放弃。 |
| `private String advanceState(` | [3173](src/main/java/impl/IRGenerator.java#L3173) | 5.7 | [3277–3289](Project6-答辩定位.html#q2-4) | 按源码顺序构造矩阵。total 使用本轮更新后的 x。 |
| `private String powers(` | [3142](src/main/java/impl/IRGenerator.java#L3142) | 5.5 | [3153–3164](Project6-答辩定位.html#q2-5) | 保存当前系数，再平方得到两倍周期的变换。 |
| `private String advanceState(` | [3173](src/main/java/impl/IRGenerator.java#L3173) | 5.9 | [3337–3349](Project6-答辩定位.html#q2-6) | 计算完整周期数，并准备矩阵系数表。 |
| `private String advanceState(` | [3173](src/main/java/impl/IRGenerator.java#L3173) | 5.9 | [3357–3361](Project6-答辩定位.html#q2-7) | 找到最低的 1 对应哪个矩阵幂。第 3390 行再清掉这一位。 |

公开样例的 i % 97 每 97 步重复。1,000,000 = 10,309 × 97 + 27。完整周期由 5 个选中的矩阵幂推进，剩余 27 步继续算。

**97 和 100003 是写死的吗？** 第 3202 行从右侧表达式读模数，3215 行提取周期。预计算的是变换系数，实际输入仍在程序运行时读取。

## 03 怎样保证优化不改变结果？

先检查程序结构和数据范围，再为编译时无法确定的条件生成运行时判断。满足条件才走快速路径，否则沿用普通路径。测试用来核对推理。

| Ctrl+F 搜定义 | 定义行 | 章节 | 指给老师看 | 这一段做什么 |
| --- | ---: | --- | --- | --- |
| `private String advanceState(` | [3173](src/main/java/impl/IRGenerator.java#L3173) | 5.7 | [3281–3289](Project6-答辩定位.html#q3-1) | 任意一步无法推导安全的系数和范围，就退出这项优化。 |
| `private String advanceState(` | [3173](src/main/java/impl/IRGenerator.java#L3173) | 5.8 | [3308–3319](Project6-答辩定位.html#q3-2) | 快速路径检查起点、周期对齐和剩余次数。 |
| `private String advanceState(` | [3173](src/main/java/impl/IRGenerator.java#L3173) | 5.8 | [3330–3335](Project6-答辩定位.html#q3-3) | 检查状态范围，用 branch 选择快速路径或后续处理。 |
| `private Void originalLoop(` | [4062](src/main/java/impl/IRGenerator.java#L4062) | 6.9 | [4195–4207](Project6-答辩定位.html#q3-4) | 剩余轮次和未识别的循环仍按原条件、原循环体处理。 |

用矩阵递推作例子。公开样例只剩 27 次时，凑不齐 97 次，程序应继续按原来的更新顺序计算。

**编译时失败和运行时失败有什么区别？** 编译时返回 null 表示不生成这种优化。运行时的分支则针对当前输入决定是否进入已经生成的快速路径。

## 04 什么循环可以向量化？

独立的逐项运算可以一起计算。求和这种有前后关系的运算，如果可以安全地分组再合并，也能向量化。直接依赖上一轮新结果的更新要保留顺序。

| Ctrl+F 搜定义 | 定义行 | 章节 | 指给老师看 | 这一段做什么 |
| --- | ---: | --- | --- | --- |
| `private List<LanePlan> vectorPlan(` | [2272](src/main/java/impl/IRGenerator.java#L2272) | 4.8 | [2281–2294](Project6-答辩定位.html#q4-1) | 分析步长、下标和循环体，确定候选方案。 |
| `private LanePlan planUpdate(` | [2421](src/main/java/impl/IRGenerator.java#L2421) | 4.8 | [2421–2428](Project6-答辩定位.html#q4-2) | 区分数组写入、求和或最值等更新。 |
| `private boolean laneInput(` | [1795](src/main/java/impl/IRGenerator.java#L1795) | 4.3 | [1795–1804](Project6-答辩定位.html#q4-3) | 单独计算每轮的贡献之前，排除对旧累加结果的直接依赖。 |
| `private Void originalLoop(` | [4062](src/main/java/impl/IRGenerator.java#L4062) | 6.9 | [4098–4108](Project6-答辩定位.html#q4-4) | 看 vectorPlan 的返回值。没有合适方案时保留顺序执行。 |
| `private void emitVectorBatch(` | [2503](src/main/java/impl/IRGenerator.java#L2503) | 4.9 | [2516–2521](Project6-答辩定位.html#q4-5) | 遍历一批中的各组，调用 emitLanes 生成向量值。 |
| `private String emitLanes(` | [1980](src/main/java/impl/IRGenerator.java#L1980) | 4.6 | [1980–1985](Project6-答辩定位.html#q4-6) | 把支持的表达式转换成八路运算。 |

可以尝试 a[i] = b[i] + 1。反例是 a[i] = a[i-1] + 1，后一轮需要刚写出的结果。

**循环展开和向量化一样吗？** 展开是一次循环中安排多份语句，减少判断次数。向量化是用一条向量指令同时处理多份数据。

## 05 怎样判断不同迭代会不会互相影响？

先看写了谁，再看读写的数组和下标。名字不同的数组参数也可能指向同一块内存。只有读写关系足够明确，才让不同迭代一起执行。

| Ctrl+F 搜定义 | 定义行 | 章节 | 指给老师看 | 这一段做什么 |
| --- | ---: | --- | --- | --- |
| `private boolean laneInput(` | [1795](src/main/java/impl/IRGenerator.java#L1795) | 4.3 | [1850–1861](Project6-答辩定位.html#q5-1) | 同一数组先核对下标，固定列冲突另加保护。 |
| `private boolean laneInput(` | [1795](src/main/java/impl/IRGenerator.java#L1795) | 4.3 | [1863–1868](Project6-答辩定位.html#q5-2) | 不同参数可能指向同一数组，这条路径还要求匹配下标。 |
| `private List<LanePlan> pointwise(` | [2243](src/main/java/impl/IRGenerator.java#L2243) | 4.8 | [2249–2257](Project6-答辩定位.html#q5-3) | 多条逐项赋值采用更严格的限制，拒绝偏移和参数别名。 |
| `private void findWrites(` | [278](src/main/java/impl/IRGenerator.java#L278) | 1.8 | [281–292](Project6-答辩定位.html#q5-4) | 这里只收集名字。数组跨轮依赖主要靠上面两个方法判断。 |

同一数组中 a[i] = a[i] + 1 通常可以逐项并行。换成 a[i] = a[i-1] + 1 就会读到前一轮的结果。

**为什么不能只看变量名？** 调用者可能把同一个数组传两次。代码还要检查地址来源、下标是否一致。多条逐项写入的路径更保守，会直接拒绝参数数组。

## 06 如何选择 AVX2 与 AVX-512？

AVX 是高级向量扩展（Advanced Vector Extensions）。256 位能装 8 个 32 位整数，512 位能装 16 个。点积路径先确认数组能缩窄，再根据处理器能力选择乘加实现。

| Ctrl+F 搜定义 | 定义行 | 章节 | 指给老师看 | 这一段做什么 |
| --- | ---: | --- | --- | --- |
| `private boolean shortDot(` | [5608](src/main/java/impl/IRGenerator.java#L5608) | 9.2 | [5623–5629](Project6-答辩定位.html#q6-1) | 确认两个紧凑数组使用同一个循环下标。 |
| `private void findShortArrays(` | [5559](src/main/java/impl/IRGenerator.java#L5559) | 9. | [5579–5590](Project6-答辩定位.html#q6-2) | 回看全局分析。全部写入都落在安全范围内，才用 16 位存储。 |
| `private String supports(` | [5595](src/main/java/impl/IRGenerator.java#L5595) | 9.1 | [5598–5603](Project6-答辩定位.html#q6-3) | 生成检测所需功能位是否全部存在的指令。 |
| `private boolean shortDot(` | [5608](src/main/java/impl/IRGenerator.java#L5608) | 9.3 | [5654–5663](Project6-答辩定位.html#q6-4) | 将基础指令集与乘加功能的检测结果合并，选择函数后再调用。 |
| `private void dotKernel(` | [5680](src/main/java/impl/IRGenerator.java#L5680) | 9.4 | [5682–5689](Project6-答辩定位.html#q6-5) | 定义两类乘加指令和最终的求和操作。 |
| `private String matchKernel(` | [5813](src/main/java/impl/IRGenerator.java#L5813) | 9.6 | [5841–5851](Project6-答辩定位.html#q6-6) | 若问过滤和计数，指这里的向量比较、统计真值和压紧结果。 |

在点积例子里，输入是 16 位，累加结果是 32 位。第 5662 行 select 选择的是函数地址，第 5663 行才调用选中的函数。

**机器不支持更宽的指令怎么办？** 这条点积路径以 AVX2 为基础。同时支持 AVX-512F 和向量神经网络指令（Vector Neural Network Instructions，VNNI）才走更宽的乘加路径。计数和筛选另有检查。

## 07 不足一批时怎么处理？

先算整批最后一个下标，确认仍满足循环条件。原来可能被条件跳过的读取还要检查数组容量。凑不齐一批就换小批，最后逐项处理。

| Ctrl+F 搜定义 | 定义行 | 章节 | 指给老师看 | 这一段做什么 |
| --- | ---: | --- | --- | --- |
| `private void batchTest(` | [1629](src/main/java/impl/IRGenerator.java#L1629) | 3.9 | [1630–1642](Project6-答辩定位.html#q7-1) | 用 起点 + 步长 × (批大小 − 1)，检查最后一项和必要的容量限制。 |
| `private boolean safeLane(` | [2104](src/main/java/impl/IRGenerator.java#L2104) | 4.7 | [2109–2113](Project6-答辩定位.html#q7-2) | 有条件保护的数组读取取最小容量，避免按较长数组误判。 |
| `private Void originalLoop(` | [4062](src/main/java/impl/IRGenerator.java#L4062) | 6.9 | [4131–4141](Project6-答辩定位.html#q7-3) | 从大批到小批，每种批大小都先调用 batchTest。 |
| `private Void originalLoop(` | [4062](src/main/java/impl/IRGenerator.java#L4062) | 6.9 | [4195–4205](Project6-答辩定位.html#q7-4) | 剩下不足一批的迭代仍然检查原条件并执行原循环体。 |
| `private void scanGroup(` | [2774](src/main/java/impl/IRGenerator.java#L2774) | 5.1 | [2783–2790](Project6-答辩定位.html#q7-5) | 若老师问数组搜索，这里在读取前同时检查物理容量和逻辑上限。 |

按八项分组，19 项就是 8 + 8 + 3。前两批一起算，最后 3 项按原循环处理。

**为什么先扩展到 64 位？** 计算最后下标时，32 位加法可能溢出。先扩展再算，避免把实际过界的一批错判为安全。

## 08 select 怎样减少跳转？为什么不能滥用？

select 根据布尔条件从两个已得到的值中选一个。只有安全时才提前计算候选值，避免多执行一次读取输入、除零或访问无效下标。

| Ctrl+F 搜定义 | 定义行 | 章节 | 指给老师看 | 这一段做什么 |
| --- | ---: | --- | --- | --- |
| `public Void visitIfStatement(` | [1363](src/main/java/impl/IRGenerator.java#L1363) | 3.5 | [1364–1373](Project6-答辩定位.html#q8-1) | 先试 select 和多分支分派，不适用时保留 if 的条件跳转。 |
| `private boolean selectValue(` | [1161](src/main/java/impl/IRGenerator.java#L1161) | 3.4 | [1161–1168](Project6-答辩定位.html#q8-2) | 检查是否能先选数组下标，或把分支合并成一次写回。 |
| `private boolean simpleValue(Splc.ExpressionContext e, List<String> seen)` | [889](src/main/java/impl/IRGenerator.java#L889) | 3.2 | [889–897](Project6-答辩定位.html#q8-3) | 检查候选表达式能不能提前计算。 |
| `private Value select(` | [1278](src/main/java/impl/IRGenerator.java#L1278) | 3.4 | [1278–1280](Project6-答辩定位.html#q8-4) | 把条件、真值和假值拼成 select i1 指令。 |
| `private boolean selectRead(` | [1136](src/main/java/impl/IRGenerator.java#L1136) | 3.4 | [1152–1156](Project6-答辩定位.html#q8-5) | 先选下标，再算地址，最后只读一遍。 |

如果两个分支都是 x = a[某个下标]，可以先选下标再 load 一次。没有被选中的下标即使越界，也不会被用来读取数组。

**select 和 phi 怎么区分？** select 看布尔条件选值。phi 看控制流从哪个基本块进入，再选对应的值。

## 09 怎样减少 load、store 和重复计算？

同一基本块内记录地址对应的最新值、等待写回的值和算过的表达式。读取优先复用，重复赋值只保留最后一次。跳转和调用时处理可能过期的数据。

| Ctrl+F 搜定义 | 定义行 | 章节 | 指给老师看 | 这一段做什么 |
| --- | ---: | --- | --- | --- |
| `private void store(` | [660](src/main/java/impl/IRGenerator.java#L660) | 2.6 | [662–675](Project6-答辩定位.html#q9-1) | 标量更新 blockValues 和 pending，共享地址立即写入并清除可能失效的记录。 |
| `private Value emitValue(` | [4539](src/main/java/impl/IRGenerator.java#L4539) | 7.6 | [4567–4576](Project6-答辩定位.html#q9-2) | 已知值就直接返回，查不到才生成 load。 |
| `private String temporary(` | [624](src/main/java/impl/IRGenerator.java#L624) | 2.5 | [625–636](Project6-答辩定位.html#q9-3) | 相同计算从 blockResults 复用。遇到函数调用先同步全局值，并保留调用本身。 |
| `private void terminate(` | [715](src/main/java/impl/IRGenerator.java#L715) | 2.7 | [715–725](Project6-答辩定位.html#q9-4) | 区分跳转和返回。返回时局部变量就要失效，只需同步全局变量。 |
| `private void startBlock(` | [686](src/main/java/impl/IRGenerator.java#L686) | 2.7 | [686–692](Project6-答辩定位.html#q9-5) | 新基本块清掉旧的值表和表达式表。 |

a = read() 后计算 a + 1，可以沿用 read 的结果。两个 read() 本身不能合并，因为每次都消耗输入。

**为何到了另一个基本块要清空？** 进入同一块可能有多条路径，上一条生成路径上的值未必适用于其他路径。

## 10 怎么解释 B02 约 13 倍的加速？

B02 是第二个隐藏测试程序。按题中的约 13 倍计算，基准程序的平均处理器用时约为我们程序的 13 倍。隐藏源码没有公开，不能从这个数字锁定是哪种优化。

| Ctrl+F 搜定义 | 定义行 | 章节 | 指给老师看 | 这一段做什么 |
| --- | ---: | --- | --- | --- |
| `private Void originalLoop(` | [4062](src/main/java/impl/IRGenerator.java#L4062) | 6.8 | [4064–4070](Project6-答辩定位.html#q10-1) | 先说明编译器按程序结构选算法。B02 没有专属函数。 |
| `private String advanceState(` | [3173](src/main/java/impl/IRGenerator.java#L3173) | 5.9 | [3337–3349](Project6-答辩定位.html#q10-2) | 可展示的例子一。用矩阵幂跳过完整周期。 |
| `private boolean foldRepeated(` | [2840](src/main/java/impl/IRGenerator.java#L2840) | 5.2 | [2840–2845](Project6-答辩定位.html#q10-3) | 可展示的例子二。识别有重复贡献的求和。 |
| `private void emitVectorBatch(` | [2503](src/main/java/impl/IRGenerator.java#L2503) | 4.9 | [2516–2521](Project6-答辩定位.html#q10-4) | 可展示的例子三。成组处理独立数据。 |

建议展示已验证的公开样例。输入 1000000 和 7，输出 52386。指出矩阵能减少迭代，再说明它只是展示机制的例子。

**如何验证加速来自某项优化？** 拿同一份可见程序，只开关这项优化，先核对输出，再在同一核心交替测量两版程序从运行到退出的处理器用时。

## 常见追问

| 追问 | 直接搜 | 行号 | 一句话 |
| --- | --- | ---: | --- |
| 尾递归 | `public Void visitReturnStatement(` | [792](src/main/java/impl/IRGenerator.java#L792) | 普通返回生成 ret。直接尾递归先求完所有新参数，再统一写回并跳到 restart。 |
| 常量除法、取余 | `private Value divideByConstant(` | [4794](src/main/java/impl/IRGenerator.java#L4794) | 对正常量除数选择移位、掩码或乘法求商，处理符号并按需计算余数。 |
| 循环不变量 | `private void hoist(` | [1478](src/main/java/impl/IRGenerator.java#L1478) | 把可安全提前执行且每次结果相同的计算移到循环外。 |
| 循环展开倍数 | `private int scalarWidth(` | [4054](src/main/java/impl/IRGenerator.java#L4054) | 按分支数量把标量展开倍数限制在 16、8 或 4。 |
| 直接跳转与短路 | `private void emitCondition(` | [4752](src/main/java/impl/IRGenerator.java#L4752) | 根据条件直接跳向真假目标，保留需要的短路顺序。 |
| 内联 | `private Value inlineCall(` | [4314](src/main/java/impl/IRGenerator.java#L4314) | 在调用处展开小函数，单独处理参数和局部作用域。 |
| 函数缓存 | `private void memoReturn(` | [356](src/main/java/impl/IRGenerator.java#L356) | 比较缓存中的全部参数。命中就复用结果，未命中才计算并保存。 |
| 32 项搜索 | `private void scanGroup(` | [2774](src/main/java/impl/IRGenerator.java#L2774) | 先判断是否能读完整组，再将比较结果压成位图，定位首个该停下的位置。 |
| 重复扫描 | `private boolean reuseScan(` | [6243](src/main/java/impl/IRGenerator.java#L6243) | 判断多次扫描能否复用，区分固定查询、重复覆盖和周期性更新。 |
| 周期检测 | `private boolean skipCycles(` | [5411](src/main/java/impl/IRGenerator.java#L5411) | 只有完整状态和输入相位再次相同时，才跳过重复的完整周期。 |
| 查询表 | `private Prefix preparePrefix(` | [4889](src/main/java/impl/IRGenerator.java#L4889) | 准备累计计数表，让重复的阈值查询可以直接取结果。 |
| 筛选与计数 | `private void compareScan(` | [5728](src/main/java/impl/IRGenerator.java#L5728) | 识别计数或筛选循环，检查长度和硬件条件，保留剩余元素。 |

[返回完整源码导航](Project6-答辩定位.html#all)　[查看本地提交包](submission.zip)
