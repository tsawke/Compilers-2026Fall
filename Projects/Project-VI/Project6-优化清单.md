# Project 6 相对 Project 5 的优化清单

点击行末编号跳转到[源码导航](Proj6-Defense.html#code/1.4)。在编辑器中搜索相同的编号，例如 `// 6.8 `。完整方法名见[源码索引](Project6-源码索引.md)。

## 减少重复计算和内存访问

1. 传播不变局部量和各调用点相同的常量实参。　[1.5](Proj6-Defense.html#code/1.5)、[2.8](Proj6-Defense.html#code/2.8)
2. 复用基本块中的相同表达式，识别加法和乘法的交换形式。　[2.5](Proj6-Defense.html#code/2.5)
3. 合并常量偏移，抵消互逆加减，省去零偏移。　[7.5](Proj6-Defense.html#code/7.5)
4. 复用数组基址、已读值和刚写入的值。　[7.1](Proj6-Defense.html#code/7.1)、[7.6](Proj6-Defense.html#code/7.6)
5. 合并重复写入，跳过无用的局部写回，按需写回全局变量。　[2.6](Proj6-Defense.html#code/2.6)、[2.7](Proj6-Defense.html#code/2.7)
6. 追踪非负整数的上界，遇到可能溢出或未知控制流时恢复保守处理。　[1.3](Proj6-Defense.html#code/1.3)、[10.3](Proj6-Defense.html#code/10.3)

## 整数运算

7. 用移位和掩码简化除以 2 的幂及取余，按需修正负数。　[7.9](Proj6-Defense.html#code/7.9)
8. 用预先计算的乘数和移位替代其他正整数常量除法。　[7.9](Proj6-Defense.html#code/7.9)
9. 让除法和取余共用商，让连续下标复用批首的余数。　[7.9](Proj6-Defense.html#code/7.9)、[4.5](Proj6-Defense.html#code/4.5)
10. 用位掩码或模逆元乘法简化余数相等、不等和整除判断。　[3.1](Proj6-Defense.html#code/3.1)
11. 用重复平方计算小常数次幂。　[7.8](Proj6-Defense.html#code/7.8)
12. 对循环不变的运行时除数预先计算倒数，批量求商、修正余数并恢复符号。　[9.8](Proj6-Defense.html#code/9.8)、[9.9](Proj6-Defense.html#code/9.9)

## 分支与函数

13. 直接按比较结果跳转，交换逻辑非的分支，合并可安全求值的逻辑比较。　[7.8](Proj6-Defense.html#code/7.8)、[7.4](Proj6-Defense.html#code/7.4)
14. 用条件选择简化赋值、交换和双变量更新，复用已比较的值。　[3.3](Proj6-Defense.html#code/3.3)、[3.4](Proj6-Defense.html#code/3.4)
15. 把条件自增、自减转为加减 0 或 1。　[3.4](Proj6-Defense.html#code/3.4)
16. 内联小函数和带条件返回的短函数，支持两层嵌套。　[2.4](Proj6-Defense.html#code/2.4)、[7.2](Proj6-Defense.html#code/7.2)
17. 把直接尾递归改成循环，复用当前栈帧。　[2.2](Proj6-Defense.html#code/2.2)、[2.9](Proj6-Defense.html#code/2.9)
18. 用完整参数缓存纯函数循环和重复递归子问题的结果。　[1.8](Proj6-Defense.html#code/1.8)、[1.9](Proj6-Defense.html#code/1.9)
19. 交错推进四个独立区间查找，分别检查剩余候选位置。　[8.6](Proj6-Defense.html#code/8.6)、[8.7](Proj6-Defense.html#code/8.7)

## 循环与数组

20. 外提循环不变量，在循环末尾直接判断是否继续。　[3.6](Proj6-Defense.html#code/3.6)、[6.9](Proj6-Defense.html#code/6.9)
21. 完全展开最多 12 次的已知短循环，其他合适的计数循环按 16 次展开。　[3.9](Proj6-Defense.html#code/3.9)、[6.9](Proj6-Defense.html#code/6.9)
22. 支持正向、反向和固定步长，每批只检查一次边界。　[3.8](Proj6-Defense.html#code/3.8)、[3.9](Proj6-Defense.html#code/3.9)
23. 用八路整数向量并行处理算术、比较、逻辑及小函数。　[4.2](Proj6-Defense.html#code/4.2)、[4.6](Proj6-Defense.html#code/4.6)
24. 连续读写数组，重排步长为 2 的读取，广播重复值。　[4.1](Proj6-Defense.html#code/4.1)、[4.4](Proj6-Defense.html#code/4.4)、[4.6](Proj6-Defense.html#code/4.6)
25. 使用向量掩码处理条件写入、筛选和计数。　[4.8](Proj6-Defense.html#code/4.8)、[4.9](Proj6-Defense.html#code/4.9)
26. 分层合并求和与最值，支持多项、双累加器和固定位置累加。　[4.7](Proj6-Defense.html#code/4.7)、[4.9](Proj6-Defense.html#code/4.9)
27. 直接复用更新后的向量求和。　[4.8](Proj6-Defense.html#code/4.8)、[4.9](Proj6-Defense.html#code/4.9)
28. 按循环类型选择 128、96、64、32 或 8 项分组，原循环处理尾部。　[6.9](Proj6-Defense.html#code/6.9)
29. 用 32 位命中图定位首个匹配，剩余范围使用八项检查与逐项比较。　[5.](Proj6-Defense.html#code/5.)、[5.1](Proj6-Defense.html#code/5.1)
30. 交换安全的二维循环顺序，按 32 个独立列并行计算。　[5.3](Proj6-Defense.html#code/5.3)
31. 把 8 项或 16 项小表装入寄存器，用下标重排代替逐项查表。　[8.4](Proj6-Defense.html#code/8.4)
32. 批量读取八个分散地址，大表只预取已验证批次内的未来地址。　[8.4](Proj6-Defense.html#code/8.4)、[8.5](Proj6-Defense.html#code/8.5)
33. 把集中写入分摊到四张计数表，按桶合并结果。　[8.3](Proj6-Defense.html#code/8.3)
34. 对完全相同的重复计数合并增量。　[8.2](Proj6-Defense.html#code/8.2)
35. 证明所有写入都在有符号 16 位范围后缩小点积数组，仍用 32 位累加。　[9.](Proj6-Defense.html#code/9.)、[9.2](Proj6-Defense.html#code/9.2)

## 重复扫描与递推

36. 相同的扫描只执行一次，按重复次数放大净增量。　[5.2](Proj6-Defense.html#code/5.2)
37. 用最小公倍数合并取模周期，单独处理余下部分。　[5.2](Proj6-Defense.html#code/5.2)
38. 按完整查询键复用扫描增量，恢复游标退出值。　[6.6](Proj6-Defense.html#code/6.6)
39. 根据模数和步长调整缓存容量，批量清空使用区域。　[6.3](Proj6-Defense.html#code/6.3)
40. 每轮还要对结果取余时，复用固定扫描的增量，照常执行取余。　[6.3](Proj6-Defense.html#code/6.3)、[6.6](Proj6-Defense.html#code/6.6)
41. 对大量阈值查询构建累计计数，用差值和补集回答六种比较。　[8.1](Proj6-Defense.html#code/8.1)、[6.5](Proj6-Defense.html#code/6.5)
42. 把仿射递推合成周期矩阵，用快速幂推进完整周期。　[5.4](Proj6-Defense.html#code/5.4)、[5.9](Proj6-Defense.html#code/5.9)
43. 对使用不同模数的独立状态分别取模，拒绝跨模数依赖。　[5.6](Proj6-Defense.html#code/5.6)、[5.7](Proj6-Defense.html#code/5.7)
44. 检查完整状态和输入相位是否重复，跳过非线性递推的完整周期。　[8.8](Proj6-Defense.html#code/8.8)、[8.9](Proj6-Defense.html#code/8.9)

## 处理器支持时启用的宽向量路径

45. 在循环外检查处理器特性，保留普通指令路径。　[9.1](Proj6-Defense.html#code/9.1)
46. 把十六项比较压成位图，统计命中位数。　[9.5](Proj6-Defense.html#code/9.5)、[9.6](Proj6-Defense.html#code/9.6)
47. 在寄存器中按原顺序压紧命中项，只向目标数组写有效元素。　[9.6](Proj6-Defense.html#code/9.6)
48. 检测同批重复下标，每个桶由最后一次出现的位置合并写回。　[9.7](Proj6-Defense.html#code/9.7)
49. 对范围已证明的整数点积使用非饱和向量乘加，普通路径使用成对乘加。　[9.3](Proj6-Defense.html#code/9.3)、[9.4](Proj6-Defense.html#code/9.4)

## 此前扩展

50. 沿所有写入传播数组和字段的取值上界，遇到别名或无法证明的写入就放弃推断。　[10.1](Proj6-Defense.html#code/10.1)、[10.3](Proj6-Defense.html#code/10.3)
51. 只读扫描只用到一两列时，把符合条件的宽结构体按列连续存放，一次取八项。　[10.2](Proj6-Defense.html#code/10.2)、[7.1](Proj6-Defense.html#code/7.1)
52. 对范围足够小的非负数，取余只需比较一次并按需减去除数。　[7.9](Proj6-Defense.html#code/7.9)
53. 把安全的 16 项加法分层合并，整组只取一次余。　[10.4](Proj6-Defense.html#code/10.4)
54. 同号且不会溢出的只读重复扫描只求一次增量，再按实际轮数计算余数。　[10.9](Proj6-Defense.html#code/10.9)
55. 缓存局部阈值、动态长度和固定二维扫描的增量，恢复正确的退出下标。　[10.5](Proj6-Defense.html#code/10.5)、[6.6](Proj6-Defense.html#code/6.6)
56. 复用纯函数参与的扫描时保留短路求值，避免提前执行除法。　[4.2](Proj6-Defense.html#code/4.2)、[10.5](Proj6-Defense.html#code/10.5)
57. 区分重复覆盖和周期更新，按阈值、相位查找，重读前和退出前补齐写入。　[10.5](Proj6-Defense.html#code/10.5)、[10.6](Proj6-Defense.html#code/10.6)、[10.7](Proj6-Defense.html#code/10.7)
58. 当累加器影响下一次更新时，缓存命中数并顺序执行更新。固定增量直接乘次数。　[6.1](Proj6-Defense.html#code/6.1)、[6.2](Proj6-Defense.html#code/6.2)
59. 只读下标链提前取四步后的下标，按原次序更新权重，短链沿用普通循环。　[10.8](Proj6-Defense.html#code/10.8)
60. 固定次数递推可带入实际下标和不变参数，逐个证明安全的输入上界，合成一次映射。　[5.6](Proj6-Defense.html#code/5.6)、[5.7](Proj6-Defense.html#code/5.7)
61. 编译时计算各次平方的系数，运行时只应用指数中为 1 的位。　[5.5](Proj6-Defense.html#code/5.5)、[5.9](Proj6-Defense.html#code/5.9)
62. 周期递推每批结束后可重新检查状态和相位，从安全边界切入快速幂。　[5.8](Proj6-Defense.html#code/5.8)、[6.9](Proj6-Defense.html#code/6.9)
63. 对递增除数并且满足条件就返回的循环，最多展开前 16 次，逐次保留边界和返回判断。　[6.7](Proj6-Defense.html#code/6.7)
64. 把非负范围证明用到八路整数。对 2 的幂用掩码取余、逻辑右移求商，值小于除数时直接得到原值或零。　[4.6](Proj6-Defense.html#code/4.6)

## 上一轮优化

65. 把非零整数统一变成真，允许安全的短路条件成批判断。　[4.6](Proj6-Defense.html#code/4.6)、[4.7](Proj6-Defense.html#code/4.7)
66. 根据最短受保护数组的长度，整批检查负下标与尾部越界。　[3.9](Proj6-Defense.html#code/3.9)、[4.7](Proj6-Defense.html#code/4.7)
67. 把只访问当前下标的多条数组更新合并处理，保留语句间的依赖。　[4.8](Proj6-Defense.html#code/4.8)、[4.9](Proj6-Defense.html#code/4.9)
68. 成批计算每轮重写的临时变量，按循环方向还原最后一次赋值。　[4.8](Proj6-Defense.html#code/4.8)、[4.9](Proj6-Defense.html#code/4.9)、[6.3](Proj6-Defense.html#code/6.3)
69. 递归检查间接下标，只有各项都能独立求值时才成批读取。　[4.3](Proj6-Defense.html#code/4.3)、[8.4](Proj6-Defense.html#code/8.4)
70. 分组求严格最小或最大值。若带筛选条件，先排除不可用位置，再取最早的有效下标。　[5.1](Proj6-Defense.html#code/5.1)、[6.8](Proj6-Defense.html#code/6.8)
71. 为不变的运行时除数计算一次缩放倒数，复用乘法和移位，修正负数。　[3.6](Proj6-Defense.html#code/3.6)、[7.7](Proj6-Defense.html#code/7.7)
72. 证明加减结果落在两个模数以内时，一次修正即可得到带符号余数。　[7.9](Proj6-Defense.html#code/7.9)、[10.3](Proj6-Defense.html#code/10.3)
73. 顺序展开的循环中共享间接寻址的数组基址和扩展下标。　[6.9](Proj6-Defense.html#code/6.9)、[7.1](Proj6-Defense.html#code/7.1)

## 本轮优化

74. 两个分支的除数相同时先选择被除数，共用一次除法或取余。　[3.4](Proj6-Defense.html#code/3.4)
75. 两条分支按同一顺序写两个整数时共用判断，第二句读取第一句的结果。双赋值含除法或取余时保留分支。　[3.4](Proj6-Defense.html#code/3.4)
76. 按固定门槛筛选候选项，保留最值第一次出现的下标。　[5.1](Proj6-Defense.html#code/5.1)
77. 严格最值比较用重叠的完整窗口处理尾部，避免重复进入逐项循环。　[5.1](Proj6-Defense.html#code/5.1)
78. 同一矩阵可读不同行的同一列，遇到固定列冲突时按原顺序处理相关的八项再恢复分组。　[3.9](Proj6-Defense.html#code/3.9)、[4.3](Proj6-Defense.html#code/4.3)、[6.9](Proj6-Defense.html#code/6.9)
79. 单下标顺序查找通过循环入口的 phi 传递位置，退出时写回。　[6.8](Proj6-Defense.html#code/6.8)
80. 按模数计算缩放倒数，将矩阵行和的固定除法变成取乘积高位。　[5.9](Proj6-Defense.html#code/5.9)
81. 证明余数在短周期后复原，用一次增量推进多段重复更新。　[6.2](Proj6-Defense.html#code/6.2)
82. 在整除后立即返回的扫描中，用前面失败的判断排除重复检查的倍数。　[6.7](Proj6-Defense.html#code/6.7)
83. 每轮只替换一个独立键时，按剩余轮次转移它在计数表中的贡献。　[8.2](Proj6-Defense.html#code/8.2)、[8.3](Proj6-Defense.html#code/8.3)

## 同一位置的条件写回

84. 两条分支写同一数组位置，且读取相同的数组元素时，对简单算术用条件选择合并写回。[3.4 sharedWrite](src/main/java/impl/IRGenerator.java#L1089)
85. 两条分支末尾都按相同步长更新循环计数器时，检查边界稳定性并复用原有循环展开。[3.8 batchPlan](src/main/java/impl/IRGenerator.java#L1562)

## 分支和跨轮复用

86. 先求条件，再把两边开头相同的一个或两个数组读取执行一次。局部声明保留在分支作用域内。　[3.4 commonRead](work/revision-round14/changes.html#commonRead)
87. 允许一边直接复制，另一边做加减乘。要求两边读取的数组元素相同，避免访问未选分支中的无效地址。　[3.4 sharedWrite](work/revision-round14/changes.html#sharedWrite)
88. 对小型动态循环，用 phi 按前驱选择初始值或上一轮结果。退出时保留零次循环的原值。后端最终决定是否使用物理寄存器。　[6.8 stateLoop](work/revision-round14/changes.html#stateLoop)
89. 整批边界检查通过才读首项。仅在能证明后一轮读取上一轮写回位置时跨批传值。每次必要的数组写入都保留。　[6.8 previousCell](work/revision-round14/changes.html#previousCell)
90. 把连续两步 x = x*c + a 与 x = x*c + b 合为 x*c*c + (a*c + b)。要求系数固定，输入项不依赖 x，使用普通 32 位整数运算。　[6.8 pairedSteps](work/revision-round14/changes.html#pairedSteps)
91. 循环内不改变条件时，先检查够不够一整批，再选择一条循环路径。剩余不足一批的部分走原来的循环。　[6.8 invariantBranch](work/revision-round14/changes.html#invariantBranch)

## 密集分支、条件读取与扫描

92. 当连续判断都比较同一个无副作用的值，且至少有四个不同的密集整数时，用 switch 分派到各个分支。保留默认路径和提前返回。七路样例的本地汇编中可以看到跳转表。　[3.5 dispatch](work/revision-round15/changes.html#dispatch)
93. 两个分支都给同一个标量赋值，且读取同一个整数数组时，先选择下标再读取一次。未选下标可以越界，因此不可提前读出两个值。　[3.4 selectRead](work/revision-round15/changes.html#selectRead)
94. 单步扫描整数数组，比较对象为常量时，用 phi 传递当前指针。停下后将相对首地址的字节差除以 4 得到下标。变量枢轴的短扫描仍使用原路径。　[6.8 pointerScan](work/revision-round15/changes.html#pointerScan)
95. 嵌套比较与逻辑非直接使用一位结果 i1。需要整数时才扩展为 i32，后续非零判断可以复用原始位。有副作用的右侧保留短路求值。　[7.4 booleanBit](work/revision-round15/changes.html#booleanBit)
96. 普通标量循环每批仍执行 16 次。包含四至五个条件的循环展开 8 次，六个及以上展开 4 次。样例同时用到了多分支分派，计时体现两项改动的合计效果。　[6.8 scalarWidth](work/revision-round15/changes.html#scalarWidth)

## 汇合写回、扫描和表达式复用

97. 要求所有分支和默认分支都写同一整数数组元素，并做相同的计数更新。只执行所选分支的计算，用 phi 按来源选值，在汇合处写回并更新计数器。　[3.5 dispatchTail](work/revision-round16/changes.html#dispatchTail)
98. 原来每批检查 8 项。对符合条件的正向扫描，先检查逻辑上界和数组容量，再用四组 8 项比较定位首个失败位置。剩余元素沿用原路径。　[5 skipScanGroups](work/revision-round16/changes.html#skipScanGroups)
99. 当上下界是已知非负常量且两个比较读取同一无副作用的值时，把 lo <= x && x < hi 转为无符号比较 x - lo < hi - lo。低于下界的值在减法后对应很大的无符号数。　[3.4 rangeBit](work/revision-round16/changes.html#rangeBit)
100. 例如先算 u = x + z，再算 v = x + y + z。只在同一基本块内确认旧结果的操作数仍是当前值时复用 x + z。只处理普通整数加法或乘法。　[7.6 reusePair](work/revision-round16/changes.html#reusePair)
