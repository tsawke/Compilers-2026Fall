# Project 2 - Parser

本目录以 `Project2(Chinese)v2.pdf` 和 `Project2(English)v2.pdf` 为规范，使用课程仓库 `project2` 分支的框架，版本为 `046537c0062d7dc7cdca2da88b104714546831e6`。源码、依赖、测试、构建脚本和提交包均保存在本目录中。

实现包含表达式优先级与结合性、局部变量完整初始化表达式的常量求值，以及规定的缺失／多余符号诊断。表达式使用同一个 `expression` 规则；参数之间缺少逗号通过指定的错误产生式处理，其余恢复沿用 ANTLR4（Another Tool for Language Recognition，另一种语言识别工具，第 4 版）的默认策略。源码注释使用简洁英文。

需要提交的三个源文件是 `Splc.g4`、`src/main/java/ConstExprVisitor.java` 和 `src/main/java/framework/project2/Project2ErrorStrategy.java`。其他 Java 框架文件保持 starter 原样。

在 Windows 上，用 PowerShell 7 在本目录执行：

```powershell
pwsh -NoLogo -NoProfile -File .\build.ps1 -Task handin
```

该命令生成并编译解析器、运行全部公开及补充测试，再生成并检查 `target/project2.zip`。需要已安装的 Java 开发工具包、Python 3，以及本地 `libs/antlr-4.13.2-complete.jar`。也可以把 `handin` 换成 `build` 或 `test`，分别只构建或构建并测试。课程提供的 Linux 流程仍可使用 `make`、`make test` 和 `make handin`。

公开测试位于 `testcases/project2`。补充测试和独立表达式参照解析器位于 `work`；最新结果写入 `work/test-results.json`，提交包校验结果写入 `work/archive-verification.json`。比较时仅统一 Windows 与 Linux 的输出换行符，其他输出逐字比较，并要求标准错误输出为空。

当前实现已通过 93 项本地程序测试：7 项官方公开测试、28 项错误诊断测试、48 项表达式专项、4 项完整程序场景，以及 6 批共 600 个固定种子的随机初始化表达式。表达式测试使用独立的 Pratt 解析器生成预期语法树和常量求值结果，覆盖同级运算、左右结合、幂运算与一元符号、后缀访问链、负数除法取模和常量求值范围。除三个提交源文件外，其余 Java 框架与 starter 逐字节一致。

上传至 OJ（Online Judge，在线评测系统）的文件是：

```text
D:\workspace\Compilers-2026Fall\Projects\Project-II\target\project2.zip
```

压缩包根目录仅有以下三个文件，没有额外目录或清单文件：

```text
Splc.g4
ConstExprVisitor.java
Project2ErrorStrategy.java
```

按照 v2 说明，直接上传该 ZIP，不自行调整包内结构。正式评分使用 20 个隐藏测试，每个 5 分，总分 100 分；本地测试通过不等同于已取得正式分数。截止时间为 2026 年 10 月 21 日 23:59，以最后一次提交为准，每组一人提交。

本次读取在线题面时，OJ 将访问重定向到登录页，因此尚未核验 Project 2 当前的即时反馈设置。两份 PDF 说明明确了隐藏测试评分，但未明确承诺即时公布结果。登录后需核对本次题面或提交记录；正式记录显示 `100 Accepted` 且 `Score` 为 `100` 时，才能确认该次提交取得公布评分规则下的满分。
