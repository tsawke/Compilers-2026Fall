# Project VI 答辩源码索引

本轮 [6,616 行版](src/main/java/impl/IRGenerator.java) 新增四项优化。[本轮双栏对照](work/revision-round16/changes.html)｜[测试与答辩速查](work/revision-round16/README.md)｜[6,499 行备份](work/revision-round16/previous/submission.zip)。旧练习与回放行号对应 6,094 行版。

打开[源码导航](Proj6-Defense.html#code/1.4)，按 `/` 搜索编号、中文关键词或方法名。按 Enter 跳转，按左右方向键逐步切换。使用编辑器时，直接在 [IRGenerator.java](src/main/java/impl/IRGenerator.java) 内按 Ctrl+F，搜索表里的英文标题或 `// 3.5 `。一级编号带点和空格，例如 `// 1. `。从评测系统下载的旧版若没有编号，可以搜方法名。

## 先走一次编译

课程入口 [Main.java](src/main/java/Main.java) 第 25–33 行把课上使用的 SPL 源程序切成词法单元，再由 parser.program() 生成解析树。generate 接收这棵树并生成 LLVM 中间表示（Intermediate Representation，IR）。本地使用 `--run-spl` 时，第 223–231 行调用编译和运行流程。第 171 行把中间表示和课程运行库一起交给 Clang，按 `-O0` 编译。程序实际运行时 read 读取输入，write 输出结果。

**[普通赋值，16 步](Proj6-Defense.html#run/same)**　从 `c = (a + b) * 2` 解释地址和值。搜 `1.4` 进入生成器，`1.5` 登记符号，`2.` 建立函数，`2.8` 访问声明和语句。在 `7.7` 看到赋值后，先到 `7.1` 取 c 的地址，再到 `7.6` 递归处理右值。`2.5` 发出加法和乘法，`2.6` 暂存新值，最后由 `7.3` 输出。输入 3 和 4，输出 14。

**[公开样例，14 步](Proj6-Defense.html#run/matrix_power)**　从 `6.4` 的 while 进入 `6.8` 选择优化。`5.6` 识别递推，`5.7` 和 `5.4` 核对输入范围并推导系数，`5.8` 生成运行时条件，`5.9` 调用 `5.5` 准备矩阵幂。运行时有 10,309 个完整周期，只需应用 5 个矩阵幂。`6.9` 保留剩余 27 步的计算。输入 1000000 和 7，输出 52386。

**[处理器适配](Proj6-Defense.html#run/x_shorts4096)**　先看 `9.` 为什么能缩小存储，再看 `9.2`、`9.3` 和 `9.4` 的点积。`9.1` 生成处理器特性检查指令，程序运行时才根据实际支持的指令集选择路径。重复下标的合并写回另见 [9.7](Proj6-Defense.html#code/9.7)。

网页中的调用顺序来自本地 Java 调试器。除普通赋值保留重复命中外，各例仅记录方法入口和长方法分节入口的首次命中。断点表示生成器到达过这行。说明优化是否生效时，请结合生成的中间代码和输入条件。

## 本轮常用入口

先看 [6.8 循环选择](Proj6-Defense.html#code/6.8)，说出原循环的读写顺序。再根据题目跳到下面的判断处，对着两版中间代码找出变化。现场用源码文件时，可直接搜索第三列。

| 例题 | 方法与行号 | 编辑器搜索 |
| --- | --- | --- |
| [屏蔽已访问位置，再更新距离](Proj6-Defense.html#topics/s_dense_paths) | [extremeScan，第 2531 行](Proj6-Defense.html#code/5.1/L2531) | `// 5.1 Find the first match` |
| [读固定列，同时逐列写回](Proj6-Defense.html#topics/s_relax_matrix) | [batchTest，第 1424 行](Proj6-Defense.html#code/3.9/L1424) | `// 3.9 Unroll and guard a batch` |
| [筛选正数中的最小值](Proj6-Defense.html#topics/p_argmix) | [extremeScan，第 2492 行](Proj6-Defense.html#code/5.1/L2492) | `// 5.1 Find the first match` |
| [最值并列时保留最早下标](Proj6-Defense.html#topics/p_argptr) | [extremeScan，第 2532 行](Proj6-Defense.html#code/5.1/L2532) | `// 5.1 Find the first match` |
| [按余数周期合并重复命中](Proj6-Defense.html#topics/s_depends) | [groupUpdates，第 3248 行](Proj6-Defense.html#code/6.2/L3248) | `// 6.2 Replay matched updates` |
| [统计后替换一个下标](Proj6-Defense.html#topics/change_wrap) | [histogram，第 4618 行](Proj6-Defense.html#code/8.3/L4618) | `// 8.3 Merge four bin streams` |
| [提前返回与冗余的整除检查](Proj6-Defense.html#topics/s_trial_division) | [peelDivisors，第 3578 行](Proj6-Defense.html#code/6.7/L3578) | `// 6.7 Peel early divisors` |
| [矩阵推进中的常量取余](Proj6-Defense.html#topics/s_iterative) | [advanceState，第 3149 行](Proj6-Defense.html#code/5.9/L3149) | `// 5.9 Advance by set bits` |
| [同一条件下的两次赋值](Proj6-Defense.html#topics/p_multi) | [selectValue，第 1080 行](Proj6-Defense.html#code/3.4/L1080) | `// 3.4 Replace safe branches with select` |
| [两边都要对同一个数取余](Proj6-Defense.html#topics/c_mix_branch) | [selectValue，第 1120 行](Proj6-Defense.html#code/3.4/L1120) | `// 3.4 Replace safe branches with select` |
| [分区扫描的下标传递](Proj6-Defense.html#topics/s_partition_sort) | [scanIndex，第 3607 行](Proj6-Defense.html#code/6.8/L3607) | `// 6.8 Choose loop optimizations` |

## 按源码顺序查找

### 1. 模块初始化与符号登记

| 搜索标题 | 源码位置 | 可直接跳转的方法 | 讲解要点 |
| --- | --- | --- | --- |
| `// 1. Module setup and symbols` | [22–30](Proj6-Defense.html#code/1./L22) | 字段与记录 | 整个模块共用一个输出缓冲区。辅助函数用集合去重，函数入口的栈槽单独暂存，最后插回入口。 |
| `// 1.1 Types and addresses` | [31–42](Proj6-Defense.html#code/1.1/L31) | 字段与记录 | Type 记类型和布局，Field 记成员位置，Address 记存储位置。只有确认没有别名的标量，才允许把写入留到后面。 |
| `// 1.2 Values and caches` | [43–70](Proj6-Defense.html#code/1.2/L43) | 字段与记录 | Value 表示一个有类型的操作数。blockValues 记当前值，pending 记尚未写回的值，共享读取遇到可能改写内存的操作就失效。 |
| `// 1.3 Limits and scope stack` | [71–128](Proj6-Defense.html#code/1.3/L71) | [upper](Proj6-Defense.html#code/1.3/L119) | 新增 scalarBatch，标出按原顺序展开的循环体。这个标志只控制批内的地址复用。 |
| `// 1.4 Start generation` | [129–165](Proj6-Defense.html#code/1.4/L129) | [emit](Proj6-Defense.html#code/1.4/L131)、[generate](Proj6-Defense.html#code/1.4/L134) | Main.translate 把解析树交给 generate。先重置状态，再用 visit 分派到程序访问器，最后补齐需要的辅助函数并返回整段中间代码。 |
| `// 1.5 Register and visit the program` | [166–215](Proj6-Defense.html#code/1.5/L166) | [visitProgram](Proj6-Defense.html#code/1.5/L168) | 登记内置函数和全局定义，分析数组及实参，再按源码顺序生成函数体。这样函数体可以查到所需的布局和已收集的事实。 |
| `// 1.6 Resolve variable types` | [216–235](Proj6-Defense.html#code/1.6/L216) | [typeOf](Proj6-Defense.html#code/1.6/L218)、[declaredType](Proj6-Defense.html#code/1.6/L223) | 先确定 int 或具名结构体，再从最内层向外包裹数组维度。多维下标每向内一步就取一层元素类型。 |
| `// 1.7 Define structs and globals` | [236–273](Proj6-Defense.html#code/1.7/L236) | [visitStructDef](Proj6-Defense.html#code/1.7/L238)、[visitGlobalVarDef](Proj6-Defense.html#code/1.7/L261) | 结构体字段按声明顺序编号。全局变量以零值建立存储，并在全局作用域记下地址。 |
| `// 1.8 Track writes and check purity` | [274–322](Proj6-Defense.html#code/1.8/L274) | [findWrites](Proj6-Defense.html#code/1.8/L276)、[pureLoop](Proj6-Defense.html#code/1.8/L294) | 递归收集赋值目标。判断函数能否记住旧结果时，检查它是否依赖参数以外的可变状态。 |
| `// 1.9 Memoize function results` | [323–400](Proj6-Defense.html#code/1.9/L323) | [repeatedCalls](Proj6-Defense.html#code/1.9/L328)、[memoReturn](Proj6-Defense.html#code/1.9/L354) | 哈希只定位候选槽。有效位和每个实参都匹配，才可复用结果。发生碰撞就执行函数体并回填。 |

### 2. 函数、基本块与变量

| 搜索标题 | 源码位置 | 可直接跳转的方法 | 讲解要点 |
| --- | --- | --- | --- |
| `// 2. Functions and basic blocks` | [401–424](Proj6-Defense.html#code/2./L401) | [visitFunctionDef](Proj6-Defense.html#code/2./L403) | 进入函数时建立新作用域，记录返回类型和形参，生成函数签名。每个函数独立管理临时值和标签。 |
| `// 2.1 Prepare the function body` | [425–454](Proj6-Defense.html#code/2.1/L425) | [visitFunctionDef（续）](Proj6-Defense.html#code/2./L403) | 每个函数开始时清空上一函数的除法记录。一个临时值只在生成它的函数中有效。 |
| `// 2.2 Bind parameters and tail calls` | [455–491](Proj6-Defense.html#code/2.2/L455) | [visitFunctionDef（续）](Proj6-Defense.html#code/2./L403) | 从 entry 开始，将参数绑定到变量。尾递归有单独的重启位置，让下一轮沿用同一栈帧。 |
| `// 2.3 Select the body and finish the function` | [492–544](Proj6-Defense.html#code/2.3/L492) | [visitFunctionDef（续）](Proj6-Defense.html#code/2./L403) | 选择普通函数体或已证明安全的缓存路径。仅对能继续执行的末尾补返回，再把栈分配插回入口。 |
| `// 2.4 Check inline candidates` | [545–603](Proj6-Defense.html#code/2.4/L545) | [returnsValue](Proj6-Defense.html#code/2.4/L547)、[alternate](Proj6-Defense.html#code/2.4/L560)、[returnPair](Proj6-Defense.html#code/2.4/L567)、[inlineReturns](Proj6-Defense.html#code/2.4/L582)、[inlineStatement](Proj6-Defense.html#code/2.4/L592) | 展开函数之前先看返回路径和每条语句能否安全求值。条件原本会挡住的危险运算要继续受保护。 |
| `// 2.5 Emit instructions and temporaries` | [604–645](Proj6-Defense.html#code/2.5/L604) | [parameter](Proj6-Defense.html#code/2.5/L606)、[instruction](Proj6-Defense.html#code/2.5/L617)、[temporary](Proj6-Defense.html#code/2.5/L622)、[emitTemporary](Proj6-Defense.html#code/2.5/L638) | 数组参数沿用传入的地址，其他参数按值保存。temporary 优先复用已有计算，确实需要时才由 emitTemporary 分配新名字。 |
| `// 2.6 Allocate slots and buffer stores` | [646–675](Proj6-Defense.html#code/2.6/L646) | [allocate](Proj6-Defense.html#code/2.6/L648)、[store](Proj6-Defense.html#code/2.6/L658) | allocate 登记栈槽，store 对可追踪的标量先记最新值。共享写入要及时可见，并使可能过期的读取失效。 |
| `// 2.7 Open and terminate blocks` | [676–742](Proj6-Defense.html#code/2.7/L676) | [label](Proj6-Defense.html#code/2.7/L678)、[startBlock](Proj6-Defense.html#code/2.7/L683)、[flushGlobals](Proj6-Defense.html#code/2.7/L700)、[terminate](Proj6-Defense.html#code/2.7/L712)、[jump](Proj6-Defense.html#code/2.7/L729)、[branch](Proj6-Defense.html#code/2.7/L734)、[truth](Proj6-Defense.html#code/2.7/L739) | 一个基本块只能有一条结束指令。跨块前提交需要保留的写入，新块重新建立可用值，避免错误复用另一条路径的结果。 |
| `// 2.8 Visit statements and locals` | [743–786](Proj6-Defense.html#code/2.8/L743) | [emitStatements](Proj6-Defense.html#code/2.8/L745)、[visitBlock](Proj6-Defense.html#code/2.8/L757)、[visitLocalVarDef](Proj6-Defense.html#code/2.8/L767) | 按语句顺序调用 visit。局部声明完成类型、栈槽和名字的绑定。遇到返回等终止指令后停止生成这条路径。 |
| `// 2.9 Return or restart` | [787–807](Proj6-Defense.html#code/2.9/L787) | [visitReturnStatement](Proj6-Defense.html#code/2.9/L789) | 普通返回直接生成 ret。符合尾递归条件时先算齐新实参，随后更新参数并跳回重启位置。 |

### 3. 分支条件与循环边界

| 搜索标题 | 源码位置 | 可直接跳转的方法 | 讲解要点 |
| --- | --- | --- | --- |
| `// 3. Conditions and loop bounds` | [808–820](Proj6-Defense.html#code/3./L808) | [inner](Proj6-Defense.html#code/3./L810)、[comparison](Proj6-Defense.html#code/3./L816) | 去掉只用于分组的括号，再区分关系比较和普通整数运算。条件最终使用一位真假值。 |
| `// 3.1 Compare remainders` | [821–878](Proj6-Defense.html#code/3.1/L821) | [compare](Proj6-Defense.html#code/3.1/L823) | 比较余数与常量时，先检查符号和取值范围。合适的整除判断可以用位运算或乘法替代整数除法。 |
| `// 3.2 Check safe evaluation` | [879–933](Proj6-Defense.html#code/3.2/L879) | [simpleValue](Proj6-Defense.html#code/3.2/L881)、[simpleValue](Proj6-Defense.html#code/3.2/L886)、[simpleLocation](Proj6-Defense.html#code/3.2/L902)、[singleWrite](Proj6-Defense.html#code/3.2/L911)、[unitUpdate](Proj6-Defense.html#code/3.2/L921)、[assigns](Proj6-Defense.html#code/3.2/L927) | 提前求两边的值可能引入本应被跳过的除零、越界或副作用。先检查表达式和地址，再决定能否用 select。 |
| `// 3.3 Select swaps and compared values` | [934–1002](Proj6-Defense.html#code/3.3/L934) | [selectExchange](Proj6-Defense.html#code/3.3/L936)、[selectCompared](Proj6-Defense.html#code/3.3/L979) | 条件交换需要同时保留两个旧值。比较已经读过的值可以复用，避免第一次写入覆盖第二次要读的数。 |
| `// 3.4 Replace safe branches with select` | [1003–1144](Proj6-Defense.html#code/3.4/L1003) | [stableReads](Proj6-Defense.html#code/3.4/L1005)、[predicate](Proj6-Defense.html#code/3.4/L1020)、[selectValue](Proj6-Defense.html#code/3.4/L1030)、[select](Proj6-Defense.html#code/3.4/L1141) | 先核对两侧能否安全求值。两边按同一顺序写两个整数时，第一次选择的结果供第二次使用。双赋值含除法或取余时保留分支。单赋值只差被除数时，先选择再算一次。 |
| `// 3.5 Build if and else blocks` | [1145–1186](Proj6-Defense.html#code/3.5/L1145) | [visitIfStatement](Proj6-Defense.html#code/3.5/L1147) | 先尝试安全的条件选择。普通 if 生成跳转和分支块，只让仍能继续的路径跳向汇合块。两边都返回时省掉汇合块。 |
| `// 3.6 Hoist invariant expressions` | [1187–1274](Proj6-Defense.html#code/3.6/L1187) | [invariant](Proj6-Defense.html#code/3.6/L1189)、[prepareDivision](Proj6-Defense.html#code/3.6/L1212)、[reciprocal](Proj6-Defense.html#code/3.6/L1226)、[fastDivide](Proj6-Defense.html#code/3.6/L1243)、[hoist](Proj6-Defense.html#code/3.6/L1262) | 除数来自循环中不变的私有整数时，先算一次乘数和移位量，每轮用乘法和右移得到商。对负数修正舍入方向，余数跟被除数同号。 |
| `// 3.7 Prove bounds stable` | [1275–1313](Proj6-Defense.html#code/3.7/L1275) | [boundNames](Proj6-Defense.html#code/3.7/L1277)、[stableBounds](Proj6-Defense.html#code/3.7/L1292) | 收集上界表达式中的变量，确认循环体不会改变这些量。上界不稳定时逐次判断更可靠。 |
| `// 3.8 Recognize counted loops` | [1314–1378](Proj6-Defense.html#code/3.8/L1314) | [batchPlan](Proj6-Defense.html#code/3.8/L1319) | 核对初始比较、计数变量、唯一更新和步长方向。检查通过后才能给出整批执行方案。 |
| `// 3.9 Unroll and guard a batch` | [1379–1431](Proj6-Defense.html#code/3.9/L1379) | [expandShortLoop](Proj6-Defense.html#code/3.9/L1381)、[batchTest](Proj6-Defense.html#code/3.9/L1407) | 检查一整批是否处在循环范围内。若每轮还读取目标数组的固定列，用无符号距离判断它是否会在本批结束前被改写。 |

### 4. 八路向量化

| 搜索标题 | 源码位置 | 可直接跳转的方法 | 讲解要点 |
| --- | --- | --- | --- |
| `// 4. Eight-lane vectorization` | [1432–1455](Proj6-Defense.html#code/4./L1432) | 字段与记录 | fixedColumn 记录与写入共享数组的一个固定下标。它只服务当前循环的成批处理，结束或放弃计划时清空。 |
| `// 4.1 Check consecutive accesses` | [1456–1493](Proj6-Defense.html#code/4.1/L1456) | [linearIndex](Proj6-Defense.html#code/4.1/L1458)、[contiguous](Proj6-Defense.html#code/4.1/L1472) | 把下标拆成计数变量与稳定偏移，区分连续、隔一项、固定和离散访问。不同访问方式需要不同的加载指令。 |
| `// 4.2 Check vector helpers` | [1494–1553](Proj6-Defense.html#code/4.2/L1494) | [lanePredicate](Proj6-Defense.html#code/4.2/L1496)、[laneFunction](Proj6-Defense.html#code/4.2/L1505)、[scalarHelper](Proj6-Defense.html#code/4.2/L1510) | 检查辅助函数能否在各路安全展开。保留条件保护的标量调用，适用范围比两边都提前求值的向量调用更宽。 |
| `// 4.3 Validate operands and aliases` | [1554–1663](Proj6-Defense.html#code/4.3/L1554) | [laneDivisor](Proj6-Defense.html#code/4.3/L1556)、[laneInput](Proj6-Defense.html#code/4.3/L1573) | 同一数组按列前进时，不同行读取同一列仍属于本轮。固定列另做运行时检查。多个固定列、相邻位置依赖或无法确认的地址关系保留顺序。 |
| `// 4.4 Broadcast and inline` | [1664–1716](Proj6-Defense.html#code/4.4/L1664) | [splat](Proj6-Defense.html#code/4.4/L1666)、[broadcast](Proj6-Defense.html#code/4.4/L1671)、[laneCall](Proj6-Defense.html#code/4.4/L1679) | 八路共用的量只求一次，再复制到每一路。内联小函数时把形参绑定到相应的向量实参。 |
| `// 4.5 Build lane indices` | [1717–1747](Proj6-Defense.html#code/4.5/L1717) | [laneIndices](Proj6-Defense.html#code/4.5/L1719) | 从当前批次的起点和步长生成各路下标。遇到规律取余时尽量共享批首的计算。 |
| `// 4.6 Emit packed arithmetic` | [1748–1872](Proj6-Defense.html#code/4.6/L1748) | [laneBit](Proj6-Defense.html#code/4.6/L1750)、[emitLanes](Proj6-Defense.html#code/4.6/L1758) | 先用非零比较将整数转为 0 或 1，再组合逻辑运算。原来的比较结果已经是 0 或 1，直接复用。 |
| `// 4.7 Plan sums and comparisons` | [1873–2003](Proj6-Defense.html#code/4.7/L1873) | [firstTest](Proj6-Defense.html#code/4.7/L1875)、[safeLane](Proj6-Defense.html#code/4.7/L1882)、[laneTest](Proj6-Defense.html#code/4.7/L1902)、[reduce](Proj6-Defense.html#code/4.7/L1916)、[sumTerm](Proj6-Defense.html#code/4.7/L1934)、[updates](Proj6-Defense.html#code/4.7/L1953)、[fixedCell](Proj6-Defense.html#code/4.7/L1961)、[parallelSums](Proj6-Defense.html#code/4.7/L1971) | 保留原来一定执行的读取。允许额外读取时，先证明一整批下标有效。后续分支含调用或危险的除法时，继续按原顺序执行。 |
| `// 4.8 Select a vector plan` | [2004–2278](Proj6-Defense.html#code/4.8/L2004) | [laneWrite](Proj6-Defense.html#code/4.8/L2006)、[pointwise](Proj6-Defense.html#code/4.8/L2021)、[vectorPlan](Proj6-Defense.html#code/4.8/L2050)、[planUpdate](Proj6-Defense.html#code/4.8/L2199) | 同一轮的多条数组写入可以分组执行，前提是每次只读写当前下标，且参数不会带来别名。每轮先覆盖的外部临时变量也可以按八项计算。 |
| `// 4.9 Emit and reduce one batch` | [2279–2354](Proj6-Defense.html#code/4.9/L2279) | [emitVectorBatch](Proj6-Defense.html#code/4.9/L2281) | 把八项结果中原程序最后一次赋的值取出来。正序选第 7 号，倒序选第 0 号。若后面还有零散迭代，它们会继续更新这个变量。 |

### 5. 查找与重复计算

| 搜索标题 | 源码位置 | 可直接跳转的方法 | 讲解要点 |
| --- | --- | --- | --- |
| `// 5. Search and repeated work` | [2355–2401](Proj6-Defense.html#code/5./L2355) | [skipScanGroups](Proj6-Defense.html#code/5./L2357) | 扫描时先判断能否跳过整组。若可能提前返回，就保留找到第一个有效位置的能力。 |
| `// 5.1 Find the first match` | [2402–2605](Proj6-Defense.html#code/5.1/L2402) | [extremeScan](Proj6-Defense.html#code/5.1/L2404)、[broadcast32](Proj6-Defense.html#code/5.1/L2539)、[scanGroup](Proj6-Defense.html#code/5.1/L2545) | 用 32 个候选共同比较固定门槛，排除不合格位置。收尾可把最后一窗向前挪，严格比较能保留最早的并列结果。 |
| `// 5.2 Fold repeated sums` | [2606–2747](Proj6-Defense.html#code/5.2/L2606) | [foldRepeated](Proj6-Defense.html#code/5.2/L2608) | 如果每轮贡献只随固定周期变化，算一个周期再按完整次数放大，剩余部分按顺序计算。 |
| `// 5.3 Group independent columns` | [2748–2845](Proj6-Defense.html#code/5.3/L2748) | [columnGroups](Proj6-Defense.html#code/5.3/L2750) | 开始另一组列计算时，清空前一循环留下的临时变量记录。列分组仍然使用原来的限制条件。 |
| `// 5.4 Derive an affine row` | [2846–2907](Proj6-Defense.html#code/5.4/L2846) | [affineRow](Proj6-Defense.html#code/5.4/L2848) | 把下一状态写成旧变量的线性组合加常数。后一句读前一句的新值时，先代入新系数，再得到下一行。 |
| `// 5.5 Precompute matrix powers` | [2908–2938](Proj6-Defense.html#code/5.5/L2908) | [powers](Proj6-Defense.html#code/5.5/L2910) | 编译器预先平方系数矩阵，保存跨 1、2、4、8 个周期的变换。每行保留自己的模数和常数项。 |
| `// 5.6 Recognize a modular recurrence` | [2939–3024](Proj6-Defense.html#code/5.6/L2939) | [advanceState](Proj6-Defense.html#code/5.6/L2941) | 识别递推变量、更新顺序、模数和下标周期。若跨模数依赖无法安全合并，就留下普通循环。 |
| `// 5.7 Prove input bounds` | [3025–3059](Proj6-Defense.html#code/5.7/L3025) | [advanceState（续）](Proj6-Defense.html#code/5.6/L2941) | 从各项的上界证明原程序每次 32 位运算都安全。运行时还要检查实际初值是否处于证明过的范围。 |
| `// 5.8 Guard the fast path` | [3060–3104](Proj6-Defense.html#code/5.8/L3060) | [advanceState（续）](Proj6-Defense.html#code/5.6/L2941) | 步数、起点相位和初值都要满足要求。条件暂时不满足时，按普通路径推进，在允许的位置重新尝试。 |
| `// 5.9 Advance by set bits` | [3105–3165](Proj6-Defense.html#code/5.9/L3105) | [advanceState（续）](Proj6-Defense.html#code/5.6/L2941) | 矩阵乘法按置位依次推进。行和小于 2 的 63 次方，编译时把除数换成向上取整的缩放倒数。运行时用宽乘法取商，再减去商乘除数。 |

### 6. 循环调度与扫描缓存

| 搜索标题 | 源码位置 | 可直接跳转的方法 | 讲解要点 |
| --- | --- | --- | --- |
| `// 6. Loop dispatch and scan caching` | [3166–3181](Proj6-Defense.html#code/6./L3166) | 字段与记录 | 区分首次计算、命中后重用和普通循环。缓存内容可能是整轮贡献，也可能只有命中次数。 |
| `// 6.1 Count matching rows` | [3182–3228](Proj6-Defense.html#code/6.1/L3182) | [countedUpdate](Proj6-Defense.html#code/6.1/L3184)、[countMatches](Proj6-Defense.html#code/6.1/L3208) | 筛选条件和每次更新互相独立时，可以先数有多少次命中。若条件读取了累加器，就得按原次序判断。 |
| `// 6.2 Replay matched updates` | [3229–3306](Proj6-Defense.html#code/6.2/L3229) | [groupUpdates](Proj6-Defense.html#code/6.2/L3231)、[replay](Proj6-Defense.html#code/6.2/L3273) | 只在命中次数已知且更新只依赖旧值时考虑合并。若每步为 x + x % d + c，余数在 p 步后回到起点，先算一段的增量，放大完整段数，尾数逐步执行。 |
| `// 6.3 Plan the scan cache` | [3307–3389](Proj6-Defense.html#code/6.3/L3307) | [prepareQuery](Proj6-Defense.html#code/6.3/L3309) | 若循环还要把临时变量的最后一次赋值带出去，仅缓存合计值就不够。此时保留循环计算。 |
| `// 6.4 Visit a while loop` | [3390–3416](Proj6-Defense.html#code/6.4/L3390) | [visitWhileStatement](Proj6-Defense.html#code/6.4/L3393) | 查这条 while 是否已登记为可复用扫描。没有登记就检查其内部循环，再进入 originalLoop。退出前补齐推迟的写入。 |
| `// 6.5 Read prefix counts` | [3417–3450](Proj6-Defense.html#code/6.5/L3417) | [visitWhileStatement（续）](Proj6-Defense.html#code/6.4/L3393) | 查询落在前缀表覆盖的范围内，直接用累计计数、相邻差值或补集求答案。超出范围还可以走普通查询。 |
| `// 6.6 Probe and fill the cache` | [3451–3516](Proj6-Defense.html#code/6.6/L3451) | [visitWhileStatement（续）](Proj6-Defense.html#code/6.4/L3393) | 比较完整键和必要的相位。命中时恢复增量或命中数，并更新退出下标。未命中就实际扫描，完成后回填。 |
| `// 6.7 Peel early divisors` | [3517–3588](Proj6-Defense.html#code/6.7/L3517) | [peelDivisors](Proj6-Defense.html#code/6.7/L3519) | 连续从 2 开始且没有提前返回时，已排除 2 和 3 的倍数。用上界和防溢出检查保护六项一组的判定，只检查余下的两项，保留最早的返回值。 |
| `// 6.8 Choose loop optimizations` | [3589–3646](Proj6-Defense.html#code/6.8/L3589) | [scanIndex](Proj6-Defense.html#code/6.8/L3591)、[originalLoop](Proj6-Defense.html#code/6.8/L3619) | 单个私有下标在数组比较后只加一或减一时，用 phi 接收初值或回边值。仍然逐项判断，离开循环才写回第一个未通过的位置。 |
| `// 6.9 Emit batches and the scalar tail` | [3647–3750](Proj6-Defense.html#code/6.9/L3647) | [originalLoop（续）](Proj6-Defense.html#code/6.8/L3619) | 有固定列冲突风险时先试 32 项和 8 项。冲突落在一组 8 项内时，按原顺序执行这 8 项，再用新的下标检查，越过冲突列后可继续成批执行。 |

### 7. 表达式与调用

| 搜索标题 | 源码位置 | 可直接跳转的方法 | 讲解要点 |
| --- | --- | --- | --- |
| `// 7. Expressions and calls` | [3751–3757](Proj6-Defense.html#code/7./L3751) | [visitExpressionStatement](Proj6-Defense.html#code/7./L3753) | 表达式语句需要保留赋值、读写和调用的效果，即使最终数值没人使用，也要先递归处理它。 |
| `// 7.1 Look up names and compute addresses` | [3758–3851](Proj6-Defense.html#code/7.1/L3758) | [lookup](Proj6-Defense.html#code/7.1/L3760)、[emitAddress](Proj6-Defense.html#code/7.1/L3774) | 一批中重复访问同一全局数组的间接下标时共用基址。有非负证明时用零扩展，否则用符号扩展。保留原来的读写顺序。 |
| `// 7.2 Inline a function body` | [3852–3912](Proj6-Defense.html#code/7.2/L3852) | [inlineCall](Proj6-Defense.html#code/7.2/L3854) | 先在调用者环境求实参，再建立被调用函数的局部绑定。展开结束后恢复原作用域，避免同名变量互相影响。 |
| `// 7.3 Evaluate arguments and call` | [3913–3953](Proj6-Defense.html#code/7.3/L3913) | [emitCall](Proj6-Defense.html#code/7.3/L3915) | 按源码顺序准备实参。数组传地址，结构体按值传递。能安全展开时内联，否则发出 call 指令。 |
| `// 7.4 Short-circuit a logical value` | [3954–3993](Proj6-Defense.html#code/7.4/L3954) | [emitLogical](Proj6-Defense.html#code/7.4/L3956) | 与运算左侧为假，或运算左侧为真，就能确定结果。右侧只在需要时执行，汇合时按实际前驱选择结果。 |
| `// 7.5 Fold constant offsets` | [3994–4024](Proj6-Defense.html#code/7.5/L3994) | [addConstant](Proj6-Defense.html#code/7.5/L4001) | 把连续的常量加减归并成一个偏移。相反的偏移抵消后，直接复用原先的操作数。 |
| `// 7.6 Read expression values` | [4025–4080](Proj6-Defense.html#code/7.6/L4025) | [emitValue](Proj6-Defense.html#code/7.6/L4027) | 立即数直接返回。变量、数组与字段先定位地址，能保证缓存有效就复用旧值，否则发出 load。 |
| `// 7.7 Assign and evaluate operators` | [4081–4197](Proj6-Defense.html#code/7.7/L4081) | [emitValue（续）](Proj6-Defense.html#code/7.6/L4027) | 先处理常量除数。若加减结果的绝对值小于两倍模数，就只做一次加减修正。循环内稳定的变量除数使用预先算好的系数，其余走通用路径。 |
| `// 7.8 Map operators and branch on conditions` | [4198–4259](Proj6-Defense.html#code/7.8/L4198) | [power](Proj6-Defense.html#code/7.8/L4200)、[binaryOpcode](Proj6-Defense.html#code/7.8/L4213)、[emitCondition](Proj6-Defense.html#code/7.8/L4235) | 小常数幂可由重复平方计算。比较按有符号整数处理。只需要跳转时直接把条件送到对应基本块。 |
| `// 7.9 Divide by constants` | [4260–4364](Proj6-Defense.html#code/7.9/L4260) | [smallRemainder](Proj6-Defense.html#code/7.9/L4262)、[divideByConstant](Proj6-Defense.html#code/7.9/L4272) | 设正模数为 d。已经证明 -2d < x < 2d 时，x ≥ d 就减 d，x ≤ -d 就加 d，其余保持原值。等于正负 d 的结果都是 0。 |

### 8. 查表、搜索与周期

| 搜索标题 | 源码位置 | 可直接跳转的方法 | 讲解要点 |
| --- | --- | --- | --- |
| `// 8. Tables, searches and cycles` | [4365–4416](Proj6-Defense.html#code/8./L4365) | [preparePrefix](Proj6-Defense.html#code/8./L4367) | 当同一批数据会被许多阈值反复查询，预先统计分布可以减少重复扫描。先判断能否收回建表成本。 |
| `// 8.1 Build prefix counts` | [4417–4468](Proj6-Defense.html#code/8.1/L4417) | [preparePrefix（续）](Proj6-Defense.html#code/8./L4367) | 初始化各值出现的次数，再累加成前缀表。表只在准备完成且查询有效时使用。 |
| `// 8.2 Recognize histogram updates` | [4469–4543](Proj6-Defense.html#code/8.2/L4469) | [histogram](Proj6-Defense.html#code/8.2/L4471) | 重复扫描同一组下标时，先把每项按总轮数计入。允许每轮结束后有一次纯标量计算的下标替换。多次改写或修改依赖计数结果时不合并。 |
| `// 8.3 Merge four bin streams` | [4544–4645](Proj6-Defense.html#code/8.3/L4544) | [histogram（续）](Proj6-Defense.html#code/8.2/L4471)、[addBin](Proj6-Defense.html#code/8.3/L4632)、[adjustBin](Proj6-Defense.html#code/8.3/L4639) | 只有后续仍有扫描、且位置在扫描范围内时，才把剩余次数从旧桶转到新桶。每次改完重读目标，这样新旧桶相同也能正确抵消。 |
| `// 8.4 Shuffle or gather lookups` | [4646–4687](Proj6-Defense.html#code/8.4/L4646) | [registerLookup](Proj6-Defense.html#code/8.4/L4648)、[permute](Proj6-Defense.html#code/8.4/L4681) | 使用已经验证过的八个下标读取同一张表。小表继续用寄存器置换。超过原有阈值的大表沿用预取和顺序回退。 |
| `// 8.5 Prefetch large tables` | [4688–4720](Proj6-Defense.html#code/8.5/L4688) | [largeStream](Proj6-Defense.html#code/8.5/L4693)、[prefetchReads](Proj6-Defense.html#code/8.5/L4701) | 对大表的间接读取，提前提示处理器准备后面会用的数据。预取位置限制在已经证明有效的批次内。 |
| `// 8.6 Recognize interval searches` | [4721–4772](Proj6-Defense.html#code/8.6/L4721) | [recordInterval](Proj6-Defense.html#code/8.6/L4728) | 检查二分查找的两个边界、中点计算、更新方向和返回值。缺少这些条件就保留普通函数。 |
| `// 8.7 Interleave four searches` | [4773–4886](Proj6-Defense.html#code/8.7/L4773) | [independent](Proj6-Defense.html#code/8.7/L4775)、[interleave](Proj6-Defense.html#code/8.7/L4782)、[testAt](Proj6-Defense.html#code/8.7/L4882) | 让四个独立查询轮流推进。一条查询等待内存时，其余查询可以工作。最后分别核实剩余候选。 |
| `// 8.8 Detect repeating states` | [4887–4950](Proj6-Defense.html#code/8.8/L4887) | [skipCycles](Proj6-Defense.html#code/8.8/L4889) | 某个变量重复还不足以证明整段循环重复。必须对照完整状态以及影响下一步的输入相位。 |
| `// 8.9 Skip whole cycles` | [4951–5013](Proj6-Defense.html#code/8.9/L4951) | [skipCycles（续）](Proj6-Defense.html#code/8.8/L4889) | 用检查点寻找重复周期。只跨过能完整放进剩余区间的周期，余数部分继续按原循环执行。 |

### 9. 机型适配与向量函数

| 搜索标题 | 源码位置 | 可直接跳转的方法 | 讲解要点 |
| --- | --- | --- | --- |
| `// 9. Hardware and vector kernels` | [5014–5070](Proj6-Defense.html#code/9./L5014) | [magnitude](Proj6-Defense.html#code/9./L5021)、[findShortArrays](Proj6-Defense.html#code/9./L5037) | 先分析数组各次写入的绝对值。满足有符号 16 位范围时才压缩适用的私有数组，运算和累加仍用 32 位。 |
| `// 9.1 Read x86 feature flags` | [5071–5083](Proj6-Defense.html#code/9.1/L5071) | [supports](Proj6-Defense.html#code/9.1/L5073) | 生成读取处理器特性位并核对掩码的指令。检查发生在生成程序运行时，具体路径由执行机器决定。 |
| `// 9.2 Recognize integer dot products` | [5084–5131](Proj6-Defense.html#code/9.2/L5084) | [shortDot](Proj6-Defense.html#code/9.2/L5086) | 检查两个输入数组、乘积归约和有效长度。只交给向量函数完整批次，剩余元素逐个计算。 |
| `// 9.3 Dispatch AVX2 or AVX-512 VNNI` | [5132–5155](Proj6-Defense.html#code/9.3/L5132) | [shortDot（续）](Proj6-Defense.html#code/9.2/L5086) | 同时检查 AVX-512 基础指令和 VNNI 点积指令。满足条件就调用融合乘加，否则使用 AVX2 成对乘加。 |
| `// 9.4 Emit the dot product kernel` | [5156–5203](Proj6-Defense.html#code/9.4/L5156) | [dotKernel](Proj6-Defense.html#code/9.4/L5158) | 两个 16 位乘积汇入一个 32 位通道。VNNI 直接累加，AVX2 先成对乘加再加到已有结果。 |
| `// 9.5 Recognize a filter or count` | [5204–5288](Proj6-Defense.html#code/9.5/L5204) | [compareScan](Proj6-Defense.html#code/9.5/L5206) | 识别连续计数或按原序写入命中项的循环。长度和处理器条件都满足时，才交给宽向量函数。 |
| `// 9.6 Count and pack matches` | [5289–5352](Proj6-Defense.html#code/9.6/L5289) | [matchKernel](Proj6-Defense.html#code/9.6/L5291) | 16 个比较生成一组掩码。数其中的 1 得到命中数。需要输出时按原顺序压紧命中项，按实际数量移动写指针。 |
| `// 9.7 Resolve repeated bin indices` | [5353–5402](Proj6-Defense.html#code/9.7/L5353) | [conflictBins](Proj6-Defense.html#code/9.7/L5355) | 记录每一路前面出现过的相同下标，算出该桶在本组出现的次数。只让最后一路写回，防止相互覆盖。 |
| `// 9.8 Prepare a shared reciprocal` | [5403–5424](Proj6-Defense.html#code/9.8/L5403) | [prepareDivisor](Proj6-Defense.html#code/9.8/L5412) | 除数在循环中不变时，先拆出符号、绝对值和整数倒数。后续每批都能复用这些数据。 |
| `// 9.9 Divide eight lanes at once` | [5425–5458](Proj6-Defense.html#code/9.9/L5425) | [laneDivide](Proj6-Defense.html#code/9.9/L5427) | 用乘积高位估算商，检查余数后修正可能少算的 1，最后恢复原本的商或余数符号。 |

### 10. 数组布局与重复扫描

| 搜索标题 | 源码位置 | 可直接跳转的方法 | 讲解要点 |
| --- | --- | --- | --- |
| `// 10. Array layout and scan reuse` | [5459–5487](Proj6-Defense.html#code/10./L5459) | [column](Proj6-Defense.html#code/10./L5472)、[maxAbs](Proj6-Defense.html#code/10./L5479) | 把绝对值上界与非负上界分开记录。前者只能说明数值大小，后者还足以证明可以使用无符号操作。 |
| `// 10.1 Bound stored values` | [5488–5519](Proj6-Defense.html#code/10.1/L5488) | [range](Proj6-Defense.html#code/10.1/L5490)、[storeRange](Proj6-Defense.html#code/10.1/L5510) | 已知合法下标小于数组长度，结合常数、加法、乘法和取余估计写入值的上界。可能溢出时返回未知。 |
| `// 10.2 Choose a column layout` | [5520–5580](Proj6-Defense.html#code/10.2/L5520) | [storageFacts](Proj6-Defense.html#code/10.2/L5522) | 重新分析模块时清空数组绝对值记录，避免复用上次编译的信息。 |
| `// 10.3 Validate every store` | [5581–5642](Proj6-Defense.html#code/10.3/L5581) | [storageFacts（续）](Proj6-Defense.html#code/10.2/L5522) | 合并同一数组的所有可追踪写入，用最大绝对值作为保守上界。出现未知写入或别名时放弃依赖这个范围的简化。 |
| `// 10.4 Group modular sums` | [5643–5718](Proj6-Defense.html#code/10.4/L5643) | [groupSum](Proj6-Defense.html#code/10.4/L5645) | 只有各项非负且整组加法不会溢出，才分层合并并在组末取一次余。否则保持逐项取余。 |
| `// 10.5 Reuse stable scans` | [5719–5852](Proj6-Defense.html#code/10.5/L5719) | [reuseScan](Proj6-Defense.html#code/10.5/L5721) | 确认两次扫描的差别能由一个键描述。重复覆盖与周期更新分别处理。存在额外可变输入就放弃复用。 |
| `// 10.6 Track the phase and pending steps` | [5853–5892](Proj6-Defense.html#code/10.6/L5853) | [rotation](Proj6-Defense.html#code/10.6/L5855)、[advance](Proj6-Defense.html#code/10.6/L5884) | 相位代表当前处于周期的哪一步，待补步数记录缓存命中期间省下的写入。两个量都按周期回绕。 |
| `// 10.7 Apply skipped updates` | [5893–5921](Proj6-Defense.html#code/10.7/L5893) | [applySkipped](Proj6-Defense.html#code/10.7/L5895) | 下次真实扫描或退出前，用待补步数乘每项的固定增量，一遍恢复数组内容，并把待补步数归零。 |
| `// 10.8 Cache four pointer hops` | [5922–6000](Proj6-Defense.html#code/10.8/L5922) | [prepareChain](Proj6-Defense.html#code/10.8/L5932) | 沿只读下标链预先求第四个后继。由此可以提早读取下一组，原来依赖先后顺序的权重更新仍逐项执行。 |
| `// 10.9 Fold repeated signed remainders` | [6001–6094](Proj6-Defense.html#code/10.9/L6001) | [repeatedRemainder](Proj6-Defense.html#code/10.9/L6003) | 一次扫描同时检查符号和原加法的溢出风险。安全时用 64 位放大整轮贡献，混合符号时保留原顺序。 |
