import { describe, expect, it } from 'vitest'
import { GRAPH_LAYOUT, computeGraphLayout } from '@/utils/graphLayout'
import type { GraphLayout, GraphLayoutNode } from '@/utils/graphLayout'

/** Canvas boxes measured in the real page at each acceptance viewport. */
const CANVASES = [
  { label: '1440x900', width: 1048, height: 724 },
  { label: '1024x768', width: 908, height: 592 },
  { label: '768x1024', width: 712, height: 848 },
  { label: '390x844', width: 362, height: 784.8 },
  { label: '320x568', width: 292, height: 508.8 },
  { label: '844x390 landscape', width: 788, height: 214 },
] as const

/** Six nodes, including a high-degree one at the largest allowed symbol size. */
const SYMBOL_SIZES = [44, 36, 36, 30, 30, 30]

interface Box {
  left: number
  top: number
  width: number
  height: number
}

function nodeBox(node: GraphLayoutNode): Box {
  return {
    left: node.x - node.size / 2,
    top: node.y - node.size / 2,
    width: node.size,
    height: node.size,
  }
}

function overlaps(a: Box, b: Box): boolean {
  return (
    a.left < b.left + b.width &&
    b.left < a.left + a.width &&
    a.top < b.top + b.height &&
    b.top < a.top + a.height
  )
}

function expectInside(box: Box, layout: GraphLayout, width: number, height: number) {
  expect(box.left).toBeGreaterThanOrEqual(0)
  expect(box.top).toBeGreaterThanOrEqual(0)
  expect(box.left + box.width).toBeLessThanOrEqual(width)
  expect(box.top + box.height).toBeLessThanOrEqual(height)
}

function checkBounds(layout: GraphLayout, width: number, height: number) {
  expect(layout.nodes).toHaveLength(SYMBOL_SIZES.length)
  const nodeBoxes = layout.nodes.map(nodeBox)
  for (const box of nodeBoxes) expectInside(box, layout, width, height)
  for (let i = 0; i < nodeBoxes.length; i += 1) {
    for (let j = i + 1; j < nodeBoxes.length; j += 1) {
      expect(overlaps(nodeBoxes[i]!, nodeBoxes[j]!)).toBe(false)
    }
  }
  if (!layout.showLabels) return
  for (const node of layout.nodes) {
    expectInside(node.label, layout, width, height)
    for (const other of nodeBoxes) expect(overlaps(node.label, other)).toBe(false)
    for (const other of layout.nodes) {
      if (other !== node) expect(overlaps(node.label, other.label)).toBe(false)
    }
  }
}

describe('computeGraphLayout', () => {
  it.each(CANVASES)('keeps every node and label inside the $label canvas', ({ width, height }) => {
    const layout = computeGraphLayout({ width, height }, SYMBOL_SIZES)

    expect(layout.showLabels).toBe(true)
    expect(layout.labelWidth).toBeGreaterThanOrEqual(GRAPH_LAYOUT.minLabelWidth)
    expect(layout.labelWidth).toBeLessThanOrEqual(GRAPH_LAYOUT.maxLabelWidth)
    checkBounds(layout, width, height)

    // Every label is a single truncated line, never wider than its cell.
    for (const node of layout.nodes) {
      expect(node.label.width).toBe(layout.labelWidth)
      expect(node.label.height).toBe(GRAPH_LAYOUT.labelHeight)
      expect(node.label.width).toBeLessThanOrEqual(width)
    }
  })

  it('uses the available width on phones instead of a fixed force margin', () => {
    const narrow = computeGraphLayout({ width: 292, height: 508.8 }, SYMBOL_SIZES)
    // 320px canvas: two columns keep the readable label width well above the
    // 40px the old header/actions layout left in the file list.
    expect(narrow.labelWidth).toBeGreaterThanOrEqual(80)
    expect(narrow.columns).toBeLessThanOrEqual(narrow.rows)

    const landscape = computeGraphLayout({ width: 788, height: 214 }, SYMBOL_SIZES)
    // Landscape is wide and short, so the grid spreads across the width and
    // keeps a single row instead of pushing the bottom label out of the canvas.
    expect(landscape.rows).toBeLessThan(landscape.columns)
    expect(landscape.showLabels).toBe(true)
  })

  it('maps node coordinates 1:1 by matching the series margins to their bounds', () => {
    const width = 908
    const height = 592
    const layout = computeGraphLayout({ width, height }, SYMBOL_SIZES)
    const xs = layout.nodes.map((node) => node.x)
    const ys = layout.nodes.map((node) => node.y)

    expect(layout.margins.left).toBeCloseTo(Math.min(...xs))
    expect(layout.margins.right).toBeCloseTo(width - Math.max(...xs))
    expect(layout.margins.top).toBeCloseTo(Math.min(...ys))
    expect(layout.margins.bottom).toBeCloseTo(height - Math.max(...ys))
    // The mapped view rect recovers the original coordinate span.
    expect(width - layout.margins.left - layout.margins.right).toBeCloseTo(
      Math.max(...xs) - Math.min(...xs),
    )
    expect(height - layout.margins.top - layout.margins.bottom).toBeCloseTo(
      Math.max(...ys) - Math.min(...ys),
    )
  })

  it('centres a single node and gives ECharts a non-zero view box', () => {
    const layout = computeGraphLayout({ width: 292, height: 508.8 }, [30])

    expect(layout.nodes).toHaveLength(1)
    const node = layout.nodes[0]!
    expect(node.x).toBeCloseTo(292 / 2, 0)
    expectInside(nodeBox(node), layout, 292, 508.8)
    expectInside(node.label, layout, 292, 508.8)
    // ECharts widens a zero-sized data bbox to 2px; the margins must match that
    // so the single node stays where the layout put it (1:1 mapping).
    expect(292 - layout.margins.left - layout.margins.right).toBeCloseTo(2)
    expect(508.8 - layout.margins.top - layout.margins.bottom).toBeCloseTo(2)
  })

  it('hides labels and shrinks symbols when a dense graph has no readable cells', () => {
    const sizes = Array.from({ length: 100 }, () => 44)
    const layout = computeGraphLayout({ width: 292, height: 508.8 }, sizes)

    expect(layout.showLabels).toBe(false)
    expect(layout.labelWidth).toBe(0)
    expect(layout.symbolScale).toBeLessThan(1)
    for (const node of layout.nodes) {
      expectInside(nodeBox(node), layout, 292, 508.8)
    }
    for (let i = 0; i < layout.nodes.length; i += 1) {
      for (let j = i + 1; j < layout.nodes.length; j += 1) {
        expect(overlaps(nodeBox(layout.nodes[i]!), nodeBox(layout.nodes[j]!))).toBe(false)
      }
    }
  })

  it('returns an empty layout for an empty graph', () => {
    const layout = computeGraphLayout({ width: 900, height: 600 }, [])
    expect(layout.nodes).toEqual([])
    expect(layout.showLabels).toBe(false)
    expect(layout.margins).toEqual({ left: 0, right: 0, top: 0, bottom: 0 })
  })
})
