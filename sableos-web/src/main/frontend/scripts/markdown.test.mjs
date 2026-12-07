/**
 * `src/utils/markdown.ts` 的回归用例。
 *
 * <p>用 Node 自带的 `node:test`，不引入 vitest / jest：前端依赖只有 `vue` + `vue-router`，
 * 为几个纯函数解析用例再加一套测试框架，会让 `package.json` 的依赖表长期背着一整套
 * 构建工具。Node 24 能直接 `--experimental-strip-types` 加载 `.ts`，解析器又是零依赖的
 * 纯函数，所以 `node --test scripts/markdown.test.mjs` 就够了。
 *
 * <p>运行：`cd sableos-web/src/main/frontend && node --test scripts/markdown.test.mjs`
 */
import assert from 'node:assert/strict'
import { test } from 'node:test'

import { parseMarkdown, parseInline, sanitizeHref } from '../src/utils/markdown.ts'

/** 把块级 token 压成便于断言的形状。 */
function kinds(blocks) {
  return blocks.map((block) => block.type)
}

/** 收集所有 token（含嵌套行内 token），用于做全局断言。 */
function walkInlines(tokens, sink = []) {
  for (const token of tokens) {
    sink.push(token)
    if (token.children) {
      walkInlines(token.children, sink)
    }
  }
  return sink
}

function allInlineTokens(blocks) {
  const sink = []
  for (const block of blocks) {
    if (block.inlines) sink.push(...block.inlines)
    if (block.paragraphs) {
      for (const paragraph of block.paragraphs) sink.push(...paragraph)
    }
    if (block.items) {
      for (const item of block.items) sink.push(...item.inlines)
    }
    if (block.header) {
      for (const cell of block.header) sink.push(...cell)
    }
    if (block.rows) {
      for (const row of block.rows) {
        for (const cell of row) sink.push(...cell)
      }
    }
  }
  return walkInlines(sink)
}

test('标题：一到六级标题都解析成 heading，级别正确', () => {
  const blocks = parseMarkdown('# 一级\n\n### 三级\n\n###### 六级')
  assert.deepEqual(kinds(blocks), ['heading', 'heading', 'heading'])
  assert.deepEqual(
    blocks.map((block) => block.level),
    [1, 3, 6],
  )
  assert.equal(blocks[0].inlines[0].text, '一级')
})

test('标题：`#` 后没有空格不是标题，七级也不是', () => {
  const blocks = parseMarkdown('#hashtag\n\n####### seven')
  assert.deepEqual(kinds(blocks), ['paragraph', 'paragraph'])
})

test('无序列表：逐项拆出 items，嵌套列表挂在子项下', () => {
  const blocks = parseMarkdown('- 甲\n- 乙\n  - 乙一\n  - 乙二\n- 丙')
  assert.deepEqual(kinds(blocks), ['list'])
  const list = blocks[0]
  assert.equal(list.ordered, false)
  assert.equal(list.items.length, 3)
  assert.equal(list.items[0].inlines[0].text, '甲')
  assert.equal(list.items[1].children.length, 1)
  assert.equal(list.items[1].children[0].items.length, 2)
  assert.equal(list.items[1].children[0].items[0].inlines[0].text, '乙一')
})

test('有序列表：保留起始序号', () => {
  const blocks = parseMarkdown('3. 三\n4. 四')
  assert.equal(blocks[0].type, 'list')
  assert.equal(blocks[0].ordered, true)
  assert.equal(blocks[0].start, 3)
  assert.equal(blocks[0].items.length, 2)
})

test('列表续行并入同一项而不是新段落', () => {
  const blocks = parseMarkdown('- 第一行\n  第二行')
  assert.deepEqual(kinds(blocks), ['list'])
  assert.equal(blocks[0].items.length, 1)
  const text = blocks[0].items[0].inlines.map((token) => token.text).join('')
  assert.equal(text, '第一行\n第二行')
})

test('粗体与斜体：** 与 * 分别产出 strong / em，并支持嵌套', () => {
  const inlines = parseInline('**粗**与*斜*与**外*内*层**')
  assert.deepEqual(
    inlines.map((token) => token.type),
    ['strong', 'text', 'em', 'text', 'strong'],
  )
  assert.equal(inlines[0].children[0].text, '粗')
  assert.equal(inlines[2].children[0].text, '斜')
  // `**外*内*层**`：外层 strong 内部再拆出 em
  assert.equal(inlines[4].type, 'strong')
  assert.deepEqual(
    inlines[4].children.map((token) => token.type),
    ['text', 'em', 'text'],
  )
  assert.equal(inlines[4].children[1].children[0].text, '内')
})

test('粗体：snake_case 里的下划线不被当成强调', () => {
  const inlines = parseInline('foo_bar_baz')
  assert.deepEqual(inlines.map((token) => token.type), ['text'])
  assert.equal(inlines[0].text, 'foo_bar_baz')
})

test('行内代码：完整保留内部的原样字符，反引号内的 ** 不再解析', () => {
  const inlines = parseInline('执行 `docker run **x**` 即可')
  const code = inlines.find((token) => token.type === 'code')
  assert.ok(code)
  assert.equal(code.text, 'docker run **x**')
  assert.equal(
    inlines.some((token) => token.type === 'strong'),
    false,
  )
})

test('行内代码：未闭合的反引号退化为普通文本', () => {
  const inlines = parseInline('here ` no close')
  assert.deepEqual(inlines.map((token) => token.type), ['text'])
  assert.equal(inlines[0].text, 'here ` no close')
})

test('围栏代码块：保留缩进与换行，语言标记被记下', () => {
  const source = ['```java', 'class A {', '    int x = 1;', '}', '```'].join('\n')
  const blocks = parseMarkdown(source)
  assert.deepEqual(kinds(blocks), ['code'])
  assert.equal(blocks[0].lang, 'java')
  assert.equal(blocks[0].text, 'class A {\n    int x = 1;\n}')
})

test('围栏代码块：代码里的 Markdown 标记按原文保留', () => {
  const source = ['```', '# not a heading', '- not a list', '**not bold**', '```'].join('\n')
  const blocks = parseMarkdown(source)
  assert.deepEqual(kinds(blocks), ['code'])
  assert.equal(blocks[0].text, '# not a heading\n- not a list\n**not bold**')
})

test('链接：http(s) 链接产出 link token，href 原样保留', () => {
  const inlines = parseInline('见 [文档](https://example.com/a?b=1#c)')
  const link = inlines.find((token) => token.type === 'link')
  assert.ok(link)
  assert.equal(link.href, 'https://example.com/a?b=1#c')
  assert.equal(link.children[0].text, '文档')
})

test('链接：相对地址与 mailto 允许', () => {
  assert.equal(sanitizeHref('/admin/sessions'), '/admin/sessions')
  assert.equal(sanitizeHref('#section'), '#section')
  assert.equal(sanitizeHref('mailto:dev@example.com'), 'mailto:dev@example.com')
  assert.equal(sanitizeHref('HTTPS://Example.com'), 'HTTPS://Example.com')
})

test('链接：javascript: 降级为纯文本，不产生可点击节点', () => {
  const source = '[点我](javascript:alert(1))'
  const blocks = parseMarkdown(source)
  const tokens = allInlineTokens(blocks)
  assert.equal(
    tokens.some((token) => token.type === 'link'),
    false,
  )
  assert.equal(
    tokens.map((token) => token.text ?? '').join(''),
    '[点我](javascript:alert(1))',
  )
  assert.equal(sanitizeHref('javascript:alert(1)'), null)
})

test('链接：data: / vbscript: / 协议相对地址一律拒绝', () => {
  assert.equal(sanitizeHref('data:text/html,<script>alert(1)</script>'), null)
  assert.equal(sanitizeHref('vbscript:msgbox(1)'), null)
  assert.equal(sanitizeHref('//evil.example.com/x'), null)
  assert.equal(sanitizeHref('  JaVaScRiPt:alert(1)'), null)
  assert.equal(sanitizeHref('java\tscript:alert(1)'), null)
})

test('安全：<script> 作为正文时只变成 text token，不会产生任何可执行结构', () => {
  const source = '<script>alert(1)</script>\n\n<img src=x onerror="alert(1)">'
  const blocks = parseMarkdown(source)
  assert.deepEqual(kinds(blocks), ['paragraph', 'paragraph'])
  const tokens = allInlineTokens(blocks)
  // 解析器只产出 text/code/strong/em/link 五种 token，没有任何 raw-html 通道
  for (const token of tokens) {
    assert.ok(['text', 'code', 'strong', 'em', 'link'].includes(token.type), token.type)
  }
  assert.equal(tokens[0].type, 'text')
  assert.equal(tokens[0].text, '<script>alert(1)</script>')
})

test('安全：链接文字里的标签同样只是文本', () => {
  const tokens = allInlineTokens(parseMarkdown('[<script>x</script>](https://example.com)'))
  const link = tokens.find((token) => token.type === 'link')
  assert.ok(link)
  assert.equal(link.children[0].type, 'text')
  assert.equal(link.children[0].text, '<script>x</script>')
})

test('未闭合围栏：不抛异常，剩余内容全部当代码块', () => {
  const source = '正文\n\n```python\ndef half('
  const blocks = parseMarkdown(source)
  assert.deepEqual(kinds(blocks), ['paragraph', 'code'])
  assert.equal(blocks[1].lang, 'python')
  assert.equal(blocks[1].text, 'def half(')
})

test('未闭合围栏：只有围栏开头、没有任何正文时也返回空代码块', () => {
  const blocks = parseMarkdown('```')
  assert.deepEqual(kinds(blocks), ['code'])
  assert.equal(blocks[0].text, '')
})

test('容错：孤立的强调符、未闭合链接、未闭合括号都不抛异常', () => {
  const samples = ['**', '*', '[', '[x](', '`', '>', '|', '---', '~~x~~', '[a](b', '#']
  for (const sample of samples) {
    assert.doesNotThrow(() => parseMarkdown(sample), sample)
  }
})

test('表格：表头、分隔行与对齐方式', () => {
  const source = ['| 名称 | 数量 | 备注 |', '| :--- | ---: | :---: |', '| a | 1 | x |'].join('\n')
  const blocks = parseMarkdown(source)
  assert.deepEqual(kinds(blocks), ['table'])
  assert.deepEqual(blocks[0].aligns, ['left', 'right', 'center'])
  assert.equal(blocks[0].header.length, 3)
  assert.equal(blocks[0].rows.length, 1)
  assert.equal(blocks[0].rows[0][1][0].text, '1')
})

test('表格：行列数不一致时按实际单元格渲染，不补空也不抛异常', () => {
  const source = ['| a | b |', '| --- | --- |', '| 1 |', '| 1 | 2 | 3 |'].join('\n')
  const blocks = parseMarkdown(source)
  assert.deepEqual(kinds(blocks), ['table'])
  assert.equal(blocks[0].rows.length, 2)
  assert.equal(blocks[0].rows[0].length, 1)
  assert.equal(blocks[0].rows[1].length, 3)
})

test('引用块：逐段保留行内结构', () => {
  const blocks = parseMarkdown('> 第一段 **粗**\n>\n> 第二段')
  assert.deepEqual(kinds(blocks), ['quote'])
  assert.equal(blocks[0].paragraphs.length, 2)
  assert.equal(
    blocks[0].paragraphs[0].some((token) => token.type === 'strong'),
    true,
  )
})

test('水平分割线识别为 rule', () => {
  assert.deepEqual(kinds(parseMarkdown('---')), ['rule'])
  assert.deepEqual(kinds(parseMarkdown('***')), ['rule'])
})

test('裸 http(s) 链接自动识别，尾随标点不并入 href', () => {
  const tokens = allInlineTokens(parseMarkdown('见 https://example.com/a。'))
  const link = tokens.find((token) => token.type === 'link')
  assert.ok(link)
  assert.equal(link.href, 'https://example.com/a')
})

test('空输入与纯空白输入返回空数组', () => {
  assert.deepEqual(parseMarkdown(''), [])
  assert.deepEqual(parseMarkdown('   \n\n  '), [])
  assert.deepEqual(parseInline(''), [])
})

test('CRLF 与 CR 换行都能正确切块', () => {
  const blocks = parseMarkdown('# 标题\r\n\r\n段落\r段落二')
  assert.deepEqual(kinds(blocks), ['heading', 'paragraph'])
})

test('性能：50k 字符混合正文在 1 秒内解析完成', () => {
  const chunk = [
    '# 标题',
    '',
    '一段带 **粗体**、*斜体*、`inline code` 与 [链接](https://example.com) 的正文。',
    '',
    '- 项目一',
    '- 项目二',
    '  - 子项',
    '',
    '```java',
    'class A { int x = 1; }',
    '```',
    '',
    '| 列一 | 列二 |',
    '| --- | --- |',
    '| a | b |',
    '',
  ].join('\n')
  let source = ''
  while (source.length < 50_000) {
    source += chunk
  }
  assert.ok(source.length >= 50_000)

  const startedAt = process.hrtime.bigint()
  const blocks = parseMarkdown(source)
  const elapsedMs = Number(process.hrtime.bigint() - startedAt) / 1e6

  assert.ok(blocks.length > 0)
  assert.ok(elapsedMs < 1000, `解析耗时 ${elapsedMs.toFixed(1)}ms，超过 1 秒上限`)
})

test('性能：50k 个未闭合标记不触发回溯灾难', () => {
  const source = '[a](b '.repeat(10_000) + '*'.repeat(5_000) + '`'.repeat(5_000)
  const startedAt = process.hrtime.bigint()
  assert.doesNotThrow(() => parseMarkdown(source))
  const elapsedMs = Number(process.hrtime.bigint() - startedAt) / 1e6
  assert.ok(elapsedMs < 1000, `解析耗时 ${elapsedMs.toFixed(1)}ms，超过 1 秒上限`)
})
