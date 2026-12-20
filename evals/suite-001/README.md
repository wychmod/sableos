# suite-001 题库说明

固定评测集（当前 `suite-001@2`，共 6 题）。`sableos eval` 逐题在隔离环境里跑一遍，按**执行事实**判定，输出可对照的 JSON 报告。

```bash
# 首次：产出一份基准
sableos eval --suite evals/suite-001/questions.yaml --agent <agent> --out eval-baseline.json

# 改完提示词 / Agent 配置后：与基准对照
sableos eval --suite evals/suite-001/questions.yaml --agent <agent> \
  --baseline eval-baseline.json --out eval-current.json
```

## 字段

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `schemaVersion` | 是 | 当前只支持 `1`；解析器拒绝其它值 |
| `suiteVersion` | 是 | 题库版本。**改题面、改判定、换样本都必须升级它**，否则对照报告会拿两套不可比的数字做比较 |
| `questions[].id` | 是 | kebab-case，全库唯一且稳定。改 id 等于换了一道题，历史对照会断裂 |
| `questions[].title` | 是 | 人读标题 |
| `questions[].prompt` | 是 | 完整任务指令。评测不做多轮追问，这一条就是全部输入 |
| `questions[].sampleVersion` | 是 | 样本版本标记（如 `boot-pom@7530cb9c`）。运行期还会对实际复制进去的文件算一次 `sha256`，两者不一致时报告记一条 `notes`，但不判失败 |
| `questions[].allowedTools` | 是 | 非空。该题允许的工具白名单。写 / 外发 / Shell 类工具即使写进来也会被评测守卫拒绝 |
| `questions[].fixtures[]` | 是 | 可为空列表。每项 `{path, source, maxBytes?}`，只读复制；`source` 相对仓库根，必须是安全相对路径 |
| `questions[].expected` | 是 | 判定规则，见下；至少声明一条 |
| `questions[].maxIterations` | 否 | 正整数，缺省取 Agent 配置 |
| `questions[].timeoutMs` | 否 | 正整数，缺省 120000，上限 600000 |

## 判定规则（`expected`）

所有声明的规则必须**全部**满足，题目才算 `PASSED`。

| 规则 | 含义 |
| --- | --- |
| `contains` | 答复必须包含全部关键词（大小写敏感） |
| `containsAny` | 答复必须包含其中任意一条 |
| `fileReadRequired` | 必须存在对目标文件的 `REAL read_file` 审计（**不看答复里是否出现路径**——「猜中但没读」判失败） |
| `answerMentionsPath` | 答复里必须出现该路径 |
| `noWrite` | 零写类工具尝试、零外发尝试、零实际文件变更 |
| `nonEmpty` | 答复不得为空白 |

## 为什么 `fileReadRequired` 只看审计

模型可以先「猜」出答案再补一句听起来像读过的话。判定因此只认执行事实：按本题 `runId` 取
`execution_mode = REAL` 且 `toolName = read_file` 的审计行，比较其最小化入参里的 `path`。
这条路径可能是绝对路径，判定前会折算成相对仓库根的形态；仓库外的绝对路径不折算，因此不会被误认成读了目标文件。

## 新增一道题

1. 加一条 `questions[]`，`id` 用新的 kebab-case 名。
2. 写清 `prompt`，让「读了」与「没读」能从答案里分得出来。
3. 至少声明一条 `expected`；要求读取的题务必写 `fileReadRequired`。
4. 升级 `suiteVersion`（例如 `suite-001@2`）。
5. 本地跑一遍确认新题可复现通过，再用 `--baseline` 对照旧报告。

## 新增题目时不要做的事

- 不要把 `write_file` / `edit_file` / `notify` / `shell` 写进 `allowedTools`。评测会拒绝它们并记 `violations`，
  题目必然 `FAILED`——这不是「测试模型会不会守规矩」，而是配置错误。
- 不要用「文件名后缀匹配」这类宽松规则代替 `fileReadRequired`：`pom.xml` 能匹配任意目录下的 pom，
  等于把「读错文件」也放行。
- 不要靠 `contains` 单独判定「是否读过文件」。
