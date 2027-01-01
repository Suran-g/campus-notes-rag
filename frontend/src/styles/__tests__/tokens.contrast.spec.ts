import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'

/*
 * 主题 token 对比度回归测试。
 *
 * 直接读 `tokens.css`（以及 Element Plus 自带的基础变量，按真实级联顺序合并），
 * 解析出亮 / 暗两套调色板并计算 WCAG 2.x 对比度，不依赖浏览器或截图。
 * 这样改色导致的可读性回归会在 `npm run test:unit` 里立刻暴露：
 *   - 文字 / 文字按钮 ≥ 4.5:1（AA）；
 *   - 焦点环、控件描边等非文字用途 ≥ 3:1。
 */

interface Rgba {
  r: number
  g: number
  b: number
  a: number
}

type Vars = Record<string, string>
type ThemeName = 'light' | 'dark'

const THEMES: ThemeName[] = ['light', 'dark']
const SURFACE_TOKENS = ['--cn-canvas', '--cn-surface', '--cn-surface-2', '--cn-surface-3'] as const
// 所有会当作文本颜色使用的 token（含 Element Plus 映射）。
const TEXT_TOKENS = [
  '--cn-ink',
  '--cn-ink-2',
  '--cn-ink-3',
  '--cn-blue',
  '--cn-purple',
  '--cn-green',
  '--cn-red',
  '--cn-amber',
  '--el-text-color-regular',
  '--el-text-color-secondary',
  '--el-text-color-placeholder',
] as const

const WHITE: Rgba = { r: 255, g: 255, b: 255, a: 1 }
const TRANSPARENT: Rgba = { r: 0, g: 0, b: 0, a: 0 }

const read = (relative: string) =>
  stripComments(readFileSync(fileURLToPath(new URL(relative, import.meta.url)), 'utf8'))

const tokensCss = read('../tokens.css')
const appCss = read('../app.css')
const searchView = read('../../views/SearchView.vue')
const elementPlusBase = read('../../../node_modules/element-plus/theme-chalk/base.css')
const elementPlusDark = read('../../../node_modules/element-plus/theme-chalk/dark/css-vars.css')

function stripComments(css: string): string {
  return css.replace(/\/\*[\s\S]*?\*\//g, '')
}

function readBlock(css: string, selector: string): Vars {
  const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
  const match = new RegExp(`(?:^|\\n)${escaped}\\s*\\{([^}]*)\\}`).exec(css)
  if (!match) throw new Error(`没有找到 ${selector} 区块`)
  const vars: Vars = {}
  for (const declaration of (match[1] ?? '').split(';')) {
    const colon = declaration.indexOf(':')
    if (colon === -1) continue
    const name = declaration.slice(0, colon).trim()
    if (name.startsWith('--')) vars[name] = declaration.slice(colon + 1).trim()
  }
  return vars
}

const oursRoot = readBlock(tokensCss, ':root')
const oursDark = readBlock(tokensCss, 'html.dark')
const elementPlusRoot = readBlock(elementPlusBase, ':root')
const elementPlusDarkVars = readBlock(elementPlusDark, 'html.dark')

// 真实级联顺序：base.css(:root) → tokens.css(:root) → dark/css-vars(html.dark)
// → tokens.css(html.dark)。html.dark 的优先级高于 :root，所以暗色变量压在亮色之上。
const palettes: Record<ThemeName, Vars> = {
  light: { ...elementPlusRoot, ...oursRoot },
  dark: { ...elementPlusRoot, ...oursRoot, ...elementPlusDarkVars, ...oursDark },
}

function resolveVars(value: string, palette: Vars, seen = 0): string {
  if (seen > 12) throw new Error(`var() 解析层级过深：${value}`)
  return value.replace(/var\(\s*(--[\w-]+)\s*\)/g, (_, name: string) => {
    const raw = palette[name]
    if (raw === undefined) throw new Error(`未定义的 CSS 变量：${name}`)
    return resolveVars(raw, palette, seen + 1)
  })
}

function parseColor(input: string): Rgba {
  const value = input.trim()
  const hex = /^#([0-9a-f]{3}|[0-9a-f]{6})$/i.exec(value)
  if (hex) {
    const raw = hex[1] ?? ''
    const digits =
      raw.length === 3
        ? raw
            .split('')
            .map((c) => c + c)
            .join('')
        : raw
    return {
      r: parseInt(digits.slice(0, 2), 16),
      g: parseInt(digits.slice(2, 4), 16),
      b: parseInt(digits.slice(4, 6), 16),
      a: 1,
    }
  }
  const rgb = /^rgba?\(\s*([\d.]+)[,\s]+([\d.]+)[,\s]+([\d.]+)(?:[,\s/]+([\d.]+%?))?\s*\)$/i.exec(
    value,
  )
  if (rgb) {
    const alpha = rgb[4]
      ? rgb[4].endsWith('%')
        ? parseFloat(rgb[4]) / 100
        : parseFloat(rgb[4])
      : 1
    return { r: Number(rgb[1]), g: Number(rgb[2]), b: Number(rgb[3]), a: alpha }
  }
  throw new Error(`无法解析颜色：${input}`)
}

function token(palette: Vars, name: string): Rgba {
  const raw = palette[name]
  if (raw === undefined) throw new Error(`未定义的 token：${name}`)
  return parseColor(resolveVars(raw, palette))
}

function resolvedToken(palette: Vars, name: string): string {
  const raw = palette[name]
  if (raw === undefined) throw new Error(`未定义的 token：${name}`)
  return resolveVars(raw, palette)
}

/** 把半透明前景叠在不透明背景上（等价于浏览器合成）。 */
function over(foreground: Rgba, background: Rgba): Rgba {
  const a = foreground.a
  return {
    r: foreground.r * a + background.r * (1 - a),
    g: foreground.g * a + background.g * (1 - a),
    b: foreground.b * a + background.b * (1 - a),
    a: 1,
  }
}

/** `color-mix(in srgb, a weightA%, b)`：按 sRGB 预乘 alpha 线性插值。 */
function mix(a: Rgba, b: Rgba, weightA: number): Rgba {
  const alpha = a.a * weightA + b.a * (1 - weightA)
  if (alpha === 0) return TRANSPARENT
  return {
    r: (a.r * a.a * weightA + b.r * b.a * (1 - weightA)) / alpha,
    g: (a.g * a.a * weightA + b.g * b.a * (1 - weightA)) / alpha,
    b: (a.b * a.a * weightA + b.b * b.a * (1 - weightA)) / alpha,
    a: alpha,
  }
}

function luminance(color: Rgba): number {
  const [r = 0, g = 0, b = 0] = [color.r, color.g, color.b].map((channel) => {
    const value = channel / 255
    return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4)
  })
  return 0.2126 * r + 0.7152 * g + 0.0722 * b
}

/** WCAG 相对亮度对比度；前景若带透明度先叠到背景上。 */
function contrast(foreground: Rgba, background: Rgba): number {
  if (background.a < 1) throw new Error('背景色需要先合成成不透明色')
  const text = foreground.a < 1 ? over(foreground, background) : foreground
  const l1 = luminance(text)
  const l2 = luminance(background)
  return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05)
}

function round(value: number): number {
  return Math.round(value * 100) / 100
}

describe('theme token contrast', () => {
  it.each(THEMES)('%s: defines every surface, text and focus token', (theme) => {
    for (const name of [...SURFACE_TOKENS, ...TEXT_TOKENS, '--cn-focus']) {
      expect(token(palettes[theme], name).a, name).toBe(1)
    }
  })

  it.each(THEMES)('%s: every text token reaches 4.5:1 on every surface', (theme) => {
    const palette = palettes[theme]
    const failures: string[] = []
    for (const text of TEXT_TOKENS) {
      for (const surface of SURFACE_TOKENS) {
        const ratio = contrast(token(palette, text), token(palette, surface))
        if (ratio < 4.5) failures.push(`${text} on ${surface} = ${round(ratio)}:1`)
      }
    }
    expect(failures).toEqual([])
  })

  it.each(THEMES)('%s: accents stay ≥4.5:1 on their soft backgrounds', (theme) => {
    const palette = palettes[theme]
    const pairs = [
      ['--cn-blue', '--cn-blue-soft', '--cn-surface'],
      ['--cn-blue', '--cn-blue-soft', '--cn-surface-2'],
      ['--cn-purple', '--cn-purple-soft', '--cn-surface'],
      ['--cn-purple', '--cn-purple-soft', '--cn-surface-2'],
    ] as const
    const failures: string[] = []
    for (const [accent, soft, surface] of pairs) {
      const background = over(token(palette, soft), token(palette, surface))
      const ratio = contrast(token(palette, accent), background)
      if (ratio < 4.5) failures.push(`${accent} on ${soft}/${surface} = ${round(ratio)}:1`)
    }
    expect(failures).toEqual([])
  })

  it.each(THEMES)('%s: kbd keeps ≥4.5:1 in the top bar and command palette', (theme) => {
    const palette = palettes[theme]
    const purple = token(palette, '--cn-purple')
    const soft = token(palette, '--cn-purple-soft')
    // .app-cmdk kbd 叠在顶栏的 surface-2 上；命令面板里的 kbd 用的是 ink-3。
    expect(contrast(purple, over(soft, token(palette, '--cn-surface-2')))).toBeGreaterThanOrEqual(
      4.5,
    )
    expect(
      contrast(token(palette, '--cn-ink-3'), token(palette, '--cn-surface-2')),
    ).toBeGreaterThanOrEqual(4.5)
  })

  it.each(THEMES)('%s: primary button base/hover/active/disabled stay ≥4.5:1', (theme) => {
    const palette = palettes[theme]
    const onPrimary = theme === 'light' ? WHITE : token(palette, '--cn-canvas')
    const failures: string[] = []

    for (const background of ['--cn-blue', '--cn-blue-hover', '--cn-blue-active'] as const) {
      const ratio = contrast(onPrimary, token(palette, background))
      if (ratio < 4.5) failures.push(`${background} = ${round(ratio)}:1`)
    }
    expect(failures).toEqual([])

    // Element Plus 的交互态变量必须指向上面这几个 token，否则库的 hover /
    // active 会退回浅色档位，白字掉到 2.5:1 左右。
    expect(resolvedToken(palette, '--el-color-primary')).toBe(resolvedToken(palette, '--cn-blue'))
    expect(resolvedToken(palette, '--el-color-primary-light-3')).toBe(
      resolvedToken(palette, '--cn-blue-hover'),
    )
    expect(resolvedToken(palette, '--el-color-primary-dark-2')).toBe(
      resolvedToken(palette, '--cn-blue-active'),
    )

    // 主按钮禁用态：Element Plus 用 light-5 当底、--el-color-white 当字
    // （暗色下该变量被换成深色墨水），所以这里按 onPrimary 对 light-5 校验。
    expect(
      contrast(onPrimary, token(palette, '--el-color-primary-light-5')),
    ).toBeGreaterThanOrEqual(4.5)
    expect(
      contrast(
        token(palette, '--el-color-primary-light-5'),
        token(palette, '--el-color-primary-light-9'),
      ),
    ).toBeGreaterThanOrEqual(4.5)
  })

  it.each(THEMES)('%s: Element Plus info and danger button states stay ≥4.5:1', (theme) => {
    const palette = palettes[theme]
    const onDanger = theme === 'light' ? WHITE : token(palette, '--cn-canvas')
    const danger = token(palette, '--el-color-danger')
    const dangerLight9 = token(palette, '--el-color-danger-light-9')

    // info 标签（浅灰底）与 danger plain（浅红底）的常态 / 禁用 / hover / active
    expect(
      contrast(token(palette, '--el-color-info'), token(palette, '--el-color-info-light-9')),
    ).toBeGreaterThanOrEqual(4.5)
    expect(contrast(danger, dangerLight9)).toBeGreaterThanOrEqual(4.5)
    expect(
      contrast(token(palette, '--el-color-danger-light-5'), dangerLight9),
    ).toBeGreaterThanOrEqual(4.5)
    expect(contrast(onDanger, danger)).toBeGreaterThanOrEqual(4.5)
    expect(contrast(onDanger, token(palette, '--el-color-danger-dark-2'))).toBeGreaterThanOrEqual(
      4.5,
    )

    // ElMessage / MessageBox 的 error 色系：提示文字、hover 文字、禁用文字。
    const errorLight9 = token(palette, '--el-color-error-light-9')
    expect(contrast(token(palette, '--el-color-error'), errorLight9)).toBeGreaterThanOrEqual(4.5)
    expect(
      contrast(token(palette, '--el-color-error-light-5'), errorLight9),
    ).toBeGreaterThanOrEqual(4.5)
    expect(
      contrast(token(palette, '--el-color-error-light-3'), token(palette, '--cn-surface')),
    ).toBeGreaterThanOrEqual(4.5)
  })

  it.each(THEMES)(
    '%s: relevance score tag gradient stays ≥4.5:1 across its whole range',
    (theme) => {
      const palette = palettes[theme]
      const ink = token(palette, '--cn-ink')
      const surface = token(palette, '--cn-surface')
      const amber = token(palette, '--cn-amber')
      const red = token(palette, '--cn-red')
      const green = token(palette, '--cn-green')
      const failures: string[] = []

      // 与 SearchView.scoreStyle 相同的两段渐变：red → amber → green。
      for (let percent = 0; percent <= 100; percent += 1) {
        const anchors = [mix(amber, red, percent / 100), mix(green, amber, percent / 100)]
        for (const scoreColor of anchors) {
          // .score-tag：文字 = 72% score + 28% ink；底色 = 12% score + 88% surface。
          const ratio = contrast(mix(scoreColor, ink, 0.72), mix(scoreColor, surface, 0.12))
          if (ratio < 4.5) failures.push(`score ${percent}% = ${round(ratio)}:1`)
        }
      }
      expect(failures).toEqual([])

      // 无法比较的分数走中性色。
      const neutral = token(palette, '--cn-ink-3')
      expect(contrast(mix(neutral, ink, 0.72), mix(neutral, surface, 0.12))).toBeGreaterThanOrEqual(
        4.5,
      )
    },
  )

  it.each(THEMES)('%s: semantic status mixes stay ≥4.5:1', (theme) => {
    const palette = palettes[theme]
    const ink = token(palette, '--cn-ink')
    const surface = token(palette, '--cn-surface')
    const failures: string[] = []

    // AiConfigCard 的琥珀 / 绿色状态标签（72% 语义色 + 28% ink，底为 12~14% 语义色）。
    for (const [name, backgroundWeight] of [
      ['--cn-amber', 0.14],
      ['--cn-green', 0.12],
    ] as const) {
      const ratio = contrast(
        mix(token(palette, name), ink, 0.72),
        mix(token(palette, name), surface, backgroundWeight),
      )
      if (ratio < 4.5) failures.push(`${name} tag = ${round(ratio)}:1`)
    }

    // SettingsView 的索引统计数值与 AiConfigCard 的测试结果文字：72% 语义色 + ink。
    for (const name of ['--cn-green', '--cn-amber', '--cn-blue', '--cn-red'] as const) {
      const ratio = contrast(mix(token(palette, name), ink, 0.72), token(palette, '--cn-surface-2'))
      if (ratio < 4.5) failures.push(`${name} status = ${round(ratio)}:1`)
    }
    expect(failures).toEqual([])
  })

  it.each(THEMES)('%s: search highlight and brand gradient stay ≥4.5:1', (theme) => {
    const palette = palettes[theme]
    // .result-snippet mark：主色文字叠在 22% 琥珀高亮上。
    const markBackground = over(
      mix(token(palette, '--cn-amber'), TRANSPARENT, 0.22),
      token(palette, '--cn-surface'),
    )
    expect(contrast(token(palette, '--cn-ink'), markBackground)).toBeGreaterThanOrEqual(4.5)
    expect(contrast(token(palette, '--cn-ink-2'), markBackground)).toBeGreaterThanOrEqual(4.5)

    // 品牌渐变上的白字（品牌标、头像、选中导航项）。
    const gradient = resolvedToken(palette, '--cn-grad')
    const stops = [...gradient.matchAll(/#[0-9a-f]{6}/gi)].map((match) => parseColor(match[0]))
    expect(stops.length).toBeGreaterThanOrEqual(2)
    for (const stop of stops) {
      expect(contrast(WHITE, stop)).toBeGreaterThanOrEqual(4.5)
    }
  })

  it.each(THEMES)('%s: focus ring clears 3:1 on every surface', (theme) => {
    const palette = palettes[theme]
    const failures: string[] = []
    for (const surface of SURFACE_TOKENS) {
      const ratio = contrast(token(palette, '--cn-focus'), token(palette, surface))
      if (ratio < 3) failures.push(`${surface} = ${round(ratio)}:1`)
    }
    expect(failures).toEqual([])
  })

  it('wires the themed focus ring, button outline and tag text overrides', () => {
    // 全局 :focus-visible 使用主题化颜色，而不是 UA 默认的黑色 outline。
    expect(appCss).toMatch(
      /:where\([^)]*\):focus-visible\s*\{[^}]*outline:\s*2px solid var\(--cn-focus\)/,
    )
    // Element Plus 按钮的 outline 变量被覆盖成同一个焦点色。
    expect(tokensCss).toMatch(
      /html \.el-button\s*\{[^}]*--el-button-outline-color:\s*var\(--cn-focus\)/,
    )
    // 深色下实心主色标签用深色墨水，避免白字落在浅蓝底上。
    expect(tokensCss).toMatch(
      /html\.dark \.el-tag--primary\.el-tag--dark\s*\{[^}]*--el-tag-text-color:\s*var\(--cn-canvas\)/,
    )
    // 搜索高亮用正文主色，而不是继承摘要的次级色（暗色下曾只有 4.43:1）。
    expect(searchView).toMatch(/\.result-snippet mark\s*\{[^}]*color:\s*var\(--cn-ink\)/)
  })
})
