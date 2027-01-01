/**
 * Bounded layout for the knowledge graph.
 *
 * ECharts' force layout has no boundary constraint: nodes and their labels drift
 * outside the chart and stay there. This module places nodes on a deterministic
 * grid inside the canvas instead. Every cell reserves room for the node symbol
 * and a one-line label below it, so a label can neither leave the canvas nor
 * overlap the neighbouring cell. Long titles are truncated to the cell width by
 * the caller (the full title stays available through the tooltip).
 */
export interface GraphViewport {
  width: number
  height: number
}

export interface GraphLabelBox {
  left: number
  top: number
  width: number
  height: number
}

export interface GraphLayoutNode {
  /** Node centre in chart pixels (matching the series view rect 1:1). */
  x: number
  y: number
  /** Rendered symbol size after any dense-graph shrinking. */
  size: number
  /** Expected label bounding box in chart pixels. */
  label: GraphLabelBox
}

export interface GraphLayout {
  nodes: GraphLayoutNode[]
  columns: number
  rows: number
  showLabels: boolean
  labelWidth: number
  labelFontSize: number
  labelLineHeight: number
  /** Scales symbol sizes down only when the graph is too dense for the canvas. */
  symbolScale: number
  /**
   * Series box margins. Setting them to the node-coordinate bounding box makes
   * ECharts map data coordinates to chart pixels 1:1, so the positions and label
   * boxes computed here are the final on-screen positions.
   */
  margins: { left: number; right: number; top: number; bottom: number }
}

export const GRAPH_LAYOUT = {
  /** Gap between the canvas edge and the outer grid cells. */
  edgePadding: 10,
  /** Distance between the node symbol and the label below it. */
  labelGap: 6,
  /** Horizontal breathing room inside a cell around the label. */
  labelPadding: 6,
  /** Single line of 11px text plus a little slack for the label bounding box. */
  labelHeight: 16,
  labelFontSize: 11,
  labelLineHeight: 15,
  minLabelWidth: 48,
  maxLabelWidth: 160,
} as const

interface GridCandidate {
  columns: number
  rows: number
  cellWidth: number
  cellHeight: number
  labelWidth: number
  score: number
}

function emptyLayout(): GraphLayout {
  return {
    nodes: [],
    columns: 0,
    rows: 0,
    showLabels: false,
    labelWidth: 0,
    labelFontSize: GRAPH_LAYOUT.labelFontSize,
    labelLineHeight: GRAPH_LAYOUT.labelLineHeight,
    symbolScale: 1,
    margins: { left: 0, right: 0, top: 0, bottom: 0 },
  }
}

/**
 * Choose the grid shape closest to the canvas aspect ratio while keeping each
 * cell wide enough for a readable label and tall enough for node + label.
 */
function pickGrid(
  nodeCount: number,
  availableWidth: number,
  availableHeight: number,
  blockHeight: number,
): GridCandidate | null {
  const aspect = availableWidth / Math.max(1, availableHeight)
  let best: GridCandidate | null = null
  for (let columns = 1; columns <= nodeCount; columns += 1) {
    const rows = Math.ceil(nodeCount / columns)
    const cellWidth = availableWidth / columns
    const cellHeight = availableHeight / rows
    const labelWidth = Math.min(
      GRAPH_LAYOUT.maxLabelWidth,
      cellWidth - 2 * GRAPH_LAYOUT.labelPadding,
    )
    if (labelWidth < GRAPH_LAYOUT.minLabelWidth || cellHeight < blockHeight) continue
    const score = Math.abs(Math.log(columns / rows / aspect))
    if (!best || score < best.score - 1e-9) {
      best = { columns, rows, cellWidth, cellHeight, labelWidth, score }
    }
  }
  return best
}

/** Dense fallback: no room for readable labels, so only keep nodes in bounds. */
function pickDenseGrid(
  nodeCount: number,
  availableWidth: number,
  availableHeight: number,
): GridCandidate {
  const aspect = availableWidth / Math.max(1, availableHeight)
  let best: GridCandidate | null = null
  for (let columns = 1; columns <= nodeCount; columns += 1) {
    const rows = Math.ceil(nodeCount / columns)
    const score = Math.abs(Math.log(columns / rows / aspect))
    if (!best || score < best.score - 1e-9) {
      best = {
        columns,
        rows,
        cellWidth: availableWidth / columns,
        cellHeight: availableHeight / rows,
        labelWidth: 0,
        score,
      }
    }
  }
  return best as GridCandidate
}

export function computeGraphLayout(
  viewport: GraphViewport,
  symbolSizes: number[],
): GraphLayout {
  const nodeCount = symbolSizes.length
  if (nodeCount === 0) return emptyLayout()

  const width = Math.max(1, viewport.width)
  const height = Math.max(1, viewport.height)
  const availableWidth = Math.max(1, width - 2 * GRAPH_LAYOUT.edgePadding)
  const availableHeight = Math.max(1, height - 2 * GRAPH_LAYOUT.edgePadding)
  const safeSizes = symbolSizes.map((size) => Math.max(4, Number.isFinite(size) ? size : 18))
  const maxSize = Math.max(...safeSizes)
  const blockHeight = maxSize + GRAPH_LAYOUT.labelGap + GRAPH_LAYOUT.labelHeight

  let grid = pickGrid(nodeCount, availableWidth, availableHeight, blockHeight)
  const showLabels = grid !== null
  let symbolScale = 1
  if (!grid) {
    grid = pickDenseGrid(nodeCount, availableWidth, availableHeight)
    // Shrink symbols just enough that dense grids keep the nodes apart.
    symbolScale = Math.min(
      1,
      (grid.cellWidth * 0.8) / maxSize,
      (grid.cellHeight * 0.8) / maxSize,
    )
  }

  const { columns, rows, cellWidth, cellHeight, labelWidth } = grid
  const labelHeight = GRAPH_LAYOUT.labelHeight
  const nodes: GraphLayoutNode[] = safeSizes.map((rawSize, index) => {
    const size = rawSize * symbolScale
    const column = index % columns
    const row = Math.floor(index / columns)
    const cellLeft = GRAPH_LAYOUT.edgePadding + column * cellWidth
    const cellTop = GRAPH_LAYOUT.edgePadding + row * cellHeight
    const x = cellLeft + cellWidth / 2
    let y: number
    if (showLabels) {
      // Centre the node + label block inside the cell so every row looks even.
      const blockTop = cellTop + (cellHeight - blockHeight) / 2
      y = blockTop + maxSize / 2
    } else {
      y = cellTop + cellHeight / 2
    }
    return {
      x,
      y,
      size,
      label: showLabels
        ? {
            left: x - labelWidth / 2,
            top: y + size / 2 + GRAPH_LAYOUT.labelGap,
            width: labelWidth,
            height: labelHeight,
          }
        : { left: x, top: y, width: 0, height: 0 },
    }
  })

  const xs = nodes.map((node) => node.x)
  const ys = nodes.map((node) => node.y)
  const minX = Math.min(...xs)
  const maxX = Math.max(...xs)
  const minY = Math.min(...ys)
  const maxY = Math.max(...ys)
  // A single row/column has no extent on one axis. ECharts widens a zero-sized
  // data bbox by 1px on each side, so widen the series box by exactly the same
  // amount; the view then stays a 1:1 mapping instead of stretching that axis.
  const padX = maxX - minX < 1e-6 ? 1 : 0
  const padY = maxY - minY < 1e-6 ? 1 : 0

  return {
    nodes,
    columns,
    rows,
    showLabels,
    labelWidth,
    labelFontSize: GRAPH_LAYOUT.labelFontSize,
    labelLineHeight: GRAPH_LAYOUT.labelLineHeight,
    symbolScale,
    margins: {
      left: minX - padX,
      right: width - maxX - padX,
      top: minY - padY,
      bottom: height - maxY - padY,
    },
  }
}
