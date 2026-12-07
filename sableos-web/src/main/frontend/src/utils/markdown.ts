/**
 * 极简 Markdown 解析器。
 *
 * <p>管理台只渲染助手回复里的常见结构（标题、列表、粗体、行内代码、围栏代码块、链接、
 * 表格），因此不引入 `marked` / `markdown-it` / `dompurify` 这类依赖，也不需要
 * `v-html`：解析结果是一组**结构化 token**，模板用 `v-for` + `v-if` 逐项渲染，
 * 任何正文都只经插值输出，天然没有 XSS 面。
 *
 * <p>三条硬约束：
 *
 * 1. **线性**：全部扫描都是一次 `charCodeAt` 顺序遍历，扫描跨度有上限，
 *    50k 字符输入不会出现正则回溯或 O(n²) 放大。
 * 2. **安全**：链接只放行 `http:` / `https:` / `mailto:` 与相对地址，
 *    `javascript:` / `data:` / `vbscript:` 等一律降级为纯文本。
 * 3. **流式友好**：未闭合的围栏代码块按「到输入末尾为止都是代码」处理，
 *    永远不抛异常，所以半个代码块刷新时不会白屏或报错。
 */

/** 行内解析的最大嵌套层数：超过后一律按纯文本，杜绝深递归爆栈。 */
const MAX_INLINE_DEPTH = 8

/** 块级解析（引用块递归）的最大嵌套层数。 */
const MAX_BLOCK_DEPTH = 4

/** 列表嵌套的最大层数。 */
const MAX_LIST_DEPTH = 6

/** 查找链接标签 `]` 与目标 `)` 的最大扫描距离，把最坏情况固定为常数。 */
const MAX_LINK_LABEL = 512
const MAX_HREF_LENGTH = 2048

/** 强调符闭合与行内代码闭合的最大扫描距离。 */
const MAX_EMPHASIS_SCAN = 1024

/** 裸链接（自动识别 `http(s)://`）的最大长度。 */
const MAX_AUTO_LINK = 2048

/** 围栏语言标记的最大长度。 */
const MAX_FENCE_LANG = 24

export interface TextToken {
  type: 'text'
  text: string
}

export interface CodeSpanToken {
  type: 'code'
  text: string
}

export interface StrongToken {
  type: 'strong'
  children: InlineToken[]
}

export interface EmphasisToken {
  type: 'em'
  children: InlineToken[]
}

export interface LinkToken {
  type: 'link'
  href: string
  children: InlineToken[]
}

export type InlineToken =
  | TextToken
  | CodeSpanToken
  | StrongToken
  | EmphasisToken
  | LinkToken

export interface HeadingBlock {
  type: 'heading'
  level: number
  inlines: InlineToken[]
}

export interface ParagraphBlock {
  type: 'paragraph'
  inlines: InlineToken[]
}

export interface CodeBlock {
  type: 'code'
  lang: string
  text: string
}

export interface ListItem {
  /** 列表项自己的正文（行内 token）。 */
  inlines: InlineToken[]
  /** 嵌套在该项下的子列表。 */
  children: ListBlock[]
}

export interface ListBlock {
  type: 'list'
  ordered: boolean
  start: number
  items: ListItem[]
}

export interface QuoteBlock {
  /** 引用块按段落摊平：逐段做行内解析，不再往下递归块级结构。 */
  type: 'quote'
  paragraphs: InlineToken[][]
}

export type TableAlign = 'left' | 'center' | 'right'

export interface TableBlock {
  type: 'table'
  aligns: TableAlign[]
  header: InlineToken[][]
  rows: InlineToken[][][]
}

export interface RuleBlock {
  type: 'rule'
}

export type BlockToken =
  | HeadingBlock
  | ParagraphBlock
  | CodeBlock
  | ListBlock
  | QuoteBlock
  | TableBlock
  | RuleBlock

/** 解析入口：把 Markdown 正文拆成块级 token 数组。 */
export function parseMarkdown(source: string): BlockToken[] {
  if (typeof source !== 'string' || source.length === 0) {
    return []
  }
  return parseBlocks(splitLines(source), 0)
}

/**
 * 链接白名单。
 *
 * <p>放行 `http:` / `https:` / `mailto:` 与相对地址；其余 scheme（`javascript:`、
 * `data:`、`vbscript:` 等）返回 `null`，调用方把它降级成纯文本而不是可点击节点。
 * 同时拒绝含控制字符的地址，避免 `java\tscript:` 这类被浏览器重新拼接的写法。
 */
export function sanitizeHref(raw: string): string | null {
  if (typeof raw !== 'string') {
    return null
  }
  const trimmed = raw.trim()
  if (trimmed.length === 0 || trimmed.length > MAX_HREF_LENGTH) {
    return null
  }
  for (let i = 0; i < trimmed.length; i++) {
    const code = trimmed.charCodeAt(i)
    if (code < 0x20 || code === 0x7f) {
      return null
    }
  }

  let start = 0
  while (start < trimmed.length && trimmed.charCodeAt(start) === 0x20) {
    start++
  }
  let end = start
  while (end < trimmed.length) {
    const code = trimmed.charCodeAt(end)
    const isAlpha = (code >= 65 && code <= 90) || (code >= 97 && code <= 122)
    const isDigit = code >= 48 && code <= 57
    const ch = trimmed[end]
    if (isAlpha || isDigit || ch === '+' || ch === '-' || ch === '.') {
      end++
    } else {
      break
    }
  }

  if (end < trimmed.length && trimmed[end] === ':') {
    const scheme = trimmed.slice(start, end).toLowerCase()
    if (scheme === 'http' || scheme === 'https' || scheme === 'mailto') {
      return trimmed
    }
    return null
  }

  // 无 scheme：拒绝协议相对地址（`//host`）与「冒号出现在路径分隔符之前」的伪 scheme。
  if (trimmed.startsWith('//')) {
    return null
  }
  const colon = trimmed.indexOf(':')
  if (colon >= 0) {
    const slash = trimmed.indexOf('/')
    const question = trimmed.indexOf('?')
    const hash = trimmed.indexOf('#')
    const boundary = minPositive(slash, question, hash)
    if (colon < boundary) {
      return null
    }
  }
  return trimmed
}

function minPositive(a: number, b: number, c: number): number {
  let value = Number.POSITIVE_INFINITY
  if (a >= 0 && a < value) value = a
  if (b >= 0 && b < value) value = b
  if (c >= 0 && c < value) value = c
  return value
}

/** 行内解析入口。`depth` 供递归调用方内部使用。 */
export function parseInline(text: string, depth = 0): InlineToken[] {
  if (typeof text !== 'string' || text.length === 0) {
    return []
  }
  if (depth > MAX_INLINE_DEPTH) {
    return [{ type: 'text', text }]
  }

  const tokens: InlineToken[] = []
  let buffer = ''
  const flush = (): void => {
    if (buffer.length > 0) {
      tokens.push({ type: 'text', text: buffer })
      buffer = ''
    }
  }

  let i = 0
  while (i < text.length) {
    const ch = text[i]

    if (ch === '\\') {
      const next = text[i + 1]
      if (next !== undefined && '\\`*_{}[]()#+-.!|~>'.includes(next)) {
        buffer += next
        i += 2
      } else {
        buffer += ch
        i++
      }
      continue
    }

    if (ch === '`') {
      const run = runLength(text, i, '`')
      const close = findBacktickRun(text, i + run, run)
      if (close >= 0) {
        flush()
        let code = text.slice(i + run, close)
        if (code.length >= 2 && code[0] === ' ' && code[code.length - 1] === ' ') {
          code = code.slice(1, -1)
        }
        tokens.push({ type: 'code', text: code })
        i = close + run
        continue
      }
      buffer += text.slice(i, i + run)
      i += run
      continue
    }

    if (ch === '*' || ch === '_') {
      const next = text[i + 1]
      if (next === undefined || next === ' ' || next === '\t' || next === '\n') {
        buffer += ch
        i++
        continue
      }
      if (ch === '_' && i > 0 && isWordChar(text[i - 1])) {
        // `snake_case_name` 不该被当成强调
        buffer += ch
        i++
        continue
      }
      const run = Math.min(runLength(text, i, ch), 3)
      if (run >= 2) {
        const close = findEmphasisClose(text, i + 2, ch, 2)
        if (close > i + 2) {
          flush()
          tokens.push({ type: 'strong', children: parseInline(text.slice(i + 2, close), depth + 1) })
          i = close + 2
          continue
        }
        buffer += text.slice(i, i + run)
        i += run
        continue
      }
      const close = findEmphasisClose(text, i + 1, ch, 1)
      if (close > i + 1) {
        flush()
        tokens.push({ type: 'em', children: parseInline(text.slice(i + 1, close), depth + 1) })
        i = close + 1
        continue
      }
      buffer += ch
      i++
      continue
    }

    if (ch === '[') {
      const closeLabel = findChar(text, i + 1, ']', MAX_LINK_LABEL)
      if (closeLabel > 0 && text[closeLabel + 1] === '(') {
        const closeTarget = findChar(text, closeLabel + 2, ')', MAX_HREF_LENGTH)
        if (closeTarget > 0) {
          const href = sanitizeHref(text.slice(closeLabel + 2, closeTarget))
          const label = text.slice(i + 1, closeLabel)
          if (href !== null && label.length > 0) {
            flush()
            tokens.push({ type: 'link', href, children: parseInline(label, depth + 1) })
            i = closeTarget + 1
            continue
          }
        }
      }
      buffer += ch
      i++
      continue
    }

    if (ch === 'h' || ch === 'H') {
      const auto = autoLinkAt(text, i)
      if (auto !== null) {
        flush()
        tokens.push({ type: 'link', href: auto.href, children: [{ type: 'text', text: auto.href }] })
        i = auto.next
        continue
      }
    }

    buffer += ch
    i++
  }

  flush()
  return tokens
}

interface AutoLink {
  href: string
  next: number
}

function autoLinkAt(text: string, index: number): AutoLink | null {
  if (index > 0 && isWordChar(text[index - 1])) {
    return null
  }
  const lower = text.slice(index, index + 8).toLowerCase()
  const isHttp = lower.startsWith('http://')
  const isHttps = lower.startsWith('https://')
  if (!isHttp && !isHttps) {
    return null
  }
  const limit = Math.min(text.length, index + MAX_AUTO_LINK)
  let end = index
  while (end < limit) {
    const ch = text[end]
    if (ch === ' ' || ch === '\t' || ch === '\n' || ch === '\r' || ch === '<' || ch === '>' || ch === '"' || ch === "'") {
      break
    }
    end++
  }
  let href = text.slice(index, end)
  while (href.length > 0 && '.,;:!?)]}。，；：！？）】'.includes(href[href.length - 1])) {
    href = href.slice(0, -1)
  }
  if (href.length <= 'https://'.length - 1) {
    return null
  }
  if (sanitizeHref(href) === null) {
    return null
  }
  return { href, next: index + href.length }
}

// ---------------------------------------------------------------------------
// 块级解析
// ---------------------------------------------------------------------------

function parseBlocks(lines: string[], depth: number): BlockToken[] {
  const blocks: BlockToken[] = []
  let i = 0
  while (i < lines.length) {
    const line = lines[i]
    if (isBlank(line)) {
      i++
      continue
    }

    const fence = fenceAt(line)
    if (fence !== null) {
      const read = readFence(lines, i, fence)
      blocks.push(read.block)
      i = read.next
      continue
    }

    const heading = headingAt(line)
    if (heading !== null) {
      blocks.push({ type: 'heading', level: heading.level, inlines: parseInline(heading.text) })
      i++
      continue
    }

    if (isRule(line)) {
      blocks.push({ type: 'rule' })
      i++
      continue
    }

    if (quoteDepth(line) >= 0) {
      const read = readQuote(lines, i, depth)
      blocks.push(read.block)
      i = read.next
      continue
    }

    const marker = listMarkerAt(line)
    if (marker !== null) {
      const read = readList(lines, i)
      blocks.push(read.block)
      i = read.next
      continue
    }

    if (isTableStart(lines, i)) {
      const read = readTable(lines, i)
      blocks.push(read.block)
      i = read.next
      continue
    }

    const buffer: string[] = [line]
    i++
    while (i < lines.length && !isBlank(lines[i]) && !startsBlock(lines, i)) {
      buffer.push(lines[i])
      i++
    }
    blocks.push({ type: 'paragraph', inlines: parseInline(buffer.join('\n')) })
  }
  return blocks
}

function startsBlock(lines: string[], index: number): boolean {
  const line = lines[index]
  return (
    fenceAt(line) !== null ||
    headingAt(line) !== null ||
    isRule(line) ||
    quoteDepth(line) >= 0 ||
    listMarkerAt(line) !== null ||
    isTableStart(lines, index)
  )
}

interface FenceInfo {
  char: string
  count: number
  lang: string
}

function fenceAt(line: string): FenceInfo | null {
  let i = 0
  while (i < line.length && line.charCodeAt(i) === 0x20) i++
  if (i > 3 || i >= line.length) {
    return null
  }
  const code = line.charCodeAt(i)
  if (code !== 0x60 && code !== 0x7e) {
    return null
  }
  let count = 0
  while (i + count < line.length && line.charCodeAt(i + count) === code) count++
  if (count < 3) {
    return null
  }
  const info = line.slice(i + count).trim()
  let lang = ''
  for (let k = 0; k < info.length && k < MAX_FENCE_LANG; k++) {
    const ch = info[k]
    const ok =
      (ch >= 'a' && ch <= 'z') ||
      (ch >= 'A' && ch <= 'Z') ||
      (ch >= '0' && ch <= '9') ||
      ch === '_' ||
      ch === '-' ||
      ch === '+' ||
      ch === '.' ||
      ch === '#'
    if (!ok) {
      break
    }
    lang += ch
  }
  return { char: String.fromCharCode(code), count, lang: lang.toLowerCase() }
}

function readFence(lines: string[], start: number, fence: FenceInfo): { block: CodeBlock; next: number } {
  const body: string[] = []
  let i = start + 1
  while (i < lines.length) {
    if (isFenceClose(lines[i], fence)) {
      i++
      break
    }
    body.push(lines[i])
    i++
  }
  // 未闭合：把剩余全部内容当代码块正文，流式刷新时也算「优雅降级」
  return { block: { type: 'code', lang: fence.lang, text: body.join('\n') }, next: i }
}

function isFenceClose(line: string, fence: FenceInfo): boolean {
  let i = 0
  while (i < line.length && line.charCodeAt(i) === 0x20) i++
  if (i > 3) {
    return false
  }
  let count = 0
  while (i + count < line.length && line[i + count] === fence.char) count++
  if (count < fence.count) {
    return false
  }
  return line.slice(i + count).trim().length === 0
}

function headingAt(line: string): { level: number; text: string } | null {
  let i = 0
  while (i < line.length && line.charCodeAt(i) === 0x20) i++
  if (i > 3 || i >= line.length || line[i] !== '#') {
    return null
  }
  let level = 0
  while (i + level < line.length && line[i + level] === '#') level++
  if (level > 6) {
    return null
  }
  const rest = line.slice(i + level)
  if (rest.length > 0 && rest[0] !== ' ' && rest[0] !== '\t') {
    return null
  }
  return { level, text: rest.trim() }
}

function isRule(line: string): boolean {
  let i = 0
  while (i < line.length && line.charCodeAt(i) === 0x20) i++
  if (i > 3) {
    return false
  }
  let marker = ''
  let count = 0
  for (; i < line.length; i++) {
    const ch = line[i]
    if (ch === ' ' || ch === '\t') continue
    if (ch !== '-' && ch !== '*' && ch !== '_') return false
    if (marker === '') marker = ch
    else if (marker !== ch) return false
    count++
  }
  return count >= 3
}

/** 返回 `>` 之后的内容起点；不是引用行时返回 -1。 */
function quoteDepth(line: string): number {
  let i = 0
  while (i < line.length && line.charCodeAt(i) === 0x20) i++
  if (i > 3 || i >= line.length || line[i] !== '>') {
    return -1
  }
  return i + 1
}

function readQuote(lines: string[], start: number, depth: number): { block: QuoteBlock; next: number } {
  const inner: string[] = []
  let i = start
  while (i < lines.length) {
    const line = lines[i]
    const at = quoteDepth(line)
    if (at < 0) {
      break
    }
    let rest = line.slice(at)
    if (rest.startsWith(' ')) {
      rest = rest.slice(1)
    }
    inner.push(rest)
    i++
  }
  if (depth >= MAX_BLOCK_DEPTH) {
    return {
      block: { type: 'quote', paragraphs: [parseInline(inner.join('\n'))] },
      next: i,
    }
  }
  const nested = parseBlocks(inner, depth + 1)
  const paragraphs: InlineToken[][] = []
  for (const block of nested) {
    if (block.type === 'paragraph' || block.type === 'heading') {
      paragraphs.push(block.inlines)
    } else if (block.type === 'code') {
      paragraphs.push([{ type: 'text', text: block.text }])
    } else if (block.type === 'list') {
      for (const item of block.items) {
        paragraphs.push(item.inlines)
      }
    }
  }
  if (paragraphs.length === 0) {
    paragraphs.push([])
  }
  return { block: { type: 'quote', paragraphs }, next: i }
}

interface ListMarker {
  indent: number
  ordered: boolean
  start: number
  content: string
}

function listMarkerAt(line: string): ListMarker | null {
  let i = 0
  while (i < line.length && (line.charCodeAt(i) === 0x20 || line.charCodeAt(i) === 0x09)) {
    i += line.charCodeAt(i) === 0x09 ? 4 : 1
  }
  if (i >= line.length) {
    return null
  }
  const ch = line[Math.min(i, line.length - 1)]
  if (ch === '-' || ch === '*' || ch === '+') {
    const after = line[i + 1]
    if (after === undefined || after === ' ' || after === '\t') {
      return { indent: i, ordered: false, start: 1, content: line.slice(i + 1).trimStart() }
    }
    return null
  }
  if (ch >= '0' && ch <= '9') {
    let digits = 0
    let j = i
    while (j < line.length && line[j] >= '0' && line[j] <= '9' && digits < 9) {
      j++
      digits++
    }
    if (digits === 0 || j >= line.length) {
      return null
    }
    const delim = line[j]
    if (delim !== '.' && delim !== ')') {
      return null
    }
    const after = line[j + 1]
    if (after !== undefined && after !== ' ' && after !== '\t') {
      return null
    }
    const value = Number(line.slice(i, j))
    return {
      indent: i,
      ordered: true,
      start: Number.isFinite(value) && value > 0 ? value : 1,
      content: line.slice(j + 1).trimStart(),
    }
  }
  return null
}

interface ListEntry {
  line: number
  indent: number
  ordered: boolean
  start: number
  text: string
}

function readList(lines: string[], start: number): { block: ListBlock; next: number } {
  const entries: ListEntry[] = []
  let i = start
  while (i < lines.length) {
    const line = lines[i]
    if (isBlank(line)) {
      let k = i + 1
      while (k < lines.length && isBlank(lines[k])) k++
      if (k < lines.length && listMarkerAt(lines[k]) !== null) {
        i = k
        continue
      }
      break
    }
    const marker = listMarkerAt(line)
    if (marker !== null) {
      entries.push({
        line: i,
        indent: marker.indent,
        ordered: marker.ordered,
        start: marker.start,
        text: marker.content,
      })
      i++
      continue
    }
    if (entries.length > 0 && !startsBlock(lines, i)) {
      const last = entries[entries.length - 1]
      const continuation = line.trim()
      last.text = last.text.length > 0 ? `${last.text}\n${continuation}` : continuation
      i++
      continue
    }
    break
  }

  const tree = buildList(entries, 0, entries.length, entries[0].indent, 0)
  if (tree.next < entries.length) {
    // 缩进比根列表还浅（或同级换了有序/无序）：交给外层当作新区块重解析
    return { block: tree.list, next: entries[tree.next].line }
  }
  return { block: tree.list, next: i }
}

function buildList(
  entries: ListEntry[],
  from: number,
  to: number,
  indent: number,
  depth: number,
): { list: ListBlock; next: number } {
  const first = entries[from]
  const list: ListBlock = { type: 'list', ordered: first.ordered, start: first.start, items: [] }
  let i = from
  while (i < to) {
    const entry = entries[i]
    if (entry.indent < indent || entry.ordered !== list.ordered) {
      break
    }
    if (entry.indent > indent) {
      if (list.items.length === 0 || depth >= MAX_LIST_DEPTH) {
        break
      }
      const child = buildList(entries, i, to, entry.indent, depth + 1)
      list.items[list.items.length - 1].children.push(child.list)
      i = child.next
      continue
    }
    list.items.push({ inlines: parseInline(entry.text), children: [] })
    i++
  }
  return { list, next: i }
}

function isTableStart(lines: string[], index: number): boolean {
  if (index + 1 >= lines.length) {
    return false
  }
  if (lines[index].indexOf('|') < 0) {
    return false
  }
  return tableAligns(lines[index + 1]).length > 0
}

function tableAligns(line: string): TableAlign[] {
  const trimmed = line.trim()
  if (trimmed.length === 0 || trimmed.indexOf('-') < 0) {
    return []
  }
  for (let i = 0; i < trimmed.length; i++) {
    const ch = trimmed[i]
    if (ch !== '|' && ch !== '-' && ch !== ':' && ch !== ' ' && ch !== '\t') {
      return []
    }
  }
  const cells = splitRow(trimmed)
  if (cells.length === 0) {
    return []
  }
  const aligns: TableAlign[] = []
  for (const cell of cells) {
    const value = cell.trim()
    if (!/^:?-+:?$/.test(value)) {
      return []
    }
    const left = value.startsWith(':')
    const right = value.endsWith(':')
    if (left && right) aligns.push('center')
    else if (right) aligns.push('right')
    else aligns.push('left')
  }
  return aligns
}

function splitRow(line: string): string[] {
  let text = line.trim()
  if (text.startsWith('|')) {
    text = text.slice(1)
  }
  if (text.endsWith('|') && !text.endsWith('\\|')) {
    text = text.slice(0, -1)
  }
  const cells: string[] = []
  let current = ''
  for (let i = 0; i < text.length; i++) {
    const ch = text[i]
    if (ch === '\\' && text[i + 1] === '|') {
      current += '|'
      i++
      continue
    }
    if (ch === '|') {
      cells.push(current.trim())
      current = ''
      continue
    }
    current += ch
  }
  cells.push(current.trim())
  return cells
}

function readTable(lines: string[], start: number): { block: TableBlock; next: number } {
  const aligns = tableAligns(lines[start + 1])
  const header = splitRow(lines[start]).map((cell) => parseInline(cell))
  const rows: InlineToken[][][] = []
  let i = start + 2
  while (i < lines.length && !isBlank(lines[i]) && lines[i].indexOf('|') >= 0) {
    rows.push(splitRow(lines[i]).map((cell) => parseInline(cell)))
    i++
  }
  return { block: { type: 'table', aligns, header, rows }, next: i }
}

// ---------------------------------------------------------------------------
// 扫描小工具
// ---------------------------------------------------------------------------

function splitLines(source: string): string[] {
  const out: string[] = []
  let start = 0
  for (let i = 0; i < source.length; i++) {
    const code = source.charCodeAt(i)
    if (code === 10) {
      out.push(source.slice(start, i))
      start = i + 1
    } else if (code === 13) {
      out.push(source.slice(start, i))
      if (source.charCodeAt(i + 1) === 10) i++
      start = i + 1
    }
  }
  out.push(source.slice(start))
  return out
}

function isBlank(line: string): boolean {
  return line.trim().length === 0
}

function isWordChar(ch: string): boolean {
  return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9') || ch === '_'
}

function runLength(text: string, index: number, ch: string): number {
  let count = 0
  while (index + count < text.length && text[index + count] === ch) count++
  return count
}

function findChar(text: string, from: number, target: string, limit: number): number {
  const end = Math.min(text.length, from + limit)
  for (let i = from; i < end; i++) {
    if (text[i] === target) return i
  }
  return -1
}

function findBacktickRun(text: string, from: number, run: number): number {
  const end = Math.min(text.length, from + MAX_EMPHASIS_SCAN)
  let i = from
  while (i < end) {
    if (text[i] === '`') {
      let count = 1
      while (i + count < text.length && text[i + count] === '`') count++
      if (count === run) {
        return i
      }
      i += count
      continue
    }
    i++
  }
  return -1
}

function findEmphasisClose(text: string, from: number, ch: string, minRun: number): number {
  const end = Math.min(text.length, from + MAX_EMPHASIS_SCAN)
  let i = from
  while (i < end) {
    if (text[i] === ch) {
      let count = 1
      while (i + count < text.length && text[i + count] === ch) count++
      if (count >= minRun && i > from && !isSpace(text[i - 1])) {
        return i
      }
      i += count
      continue
    }
    i++
  }
  return -1
}

function isSpace(ch: string): boolean {
  return ch === ' ' || ch === '\t' || ch === '\n' || ch === '\r'
}
