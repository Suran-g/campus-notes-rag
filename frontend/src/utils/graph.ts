import type { GraphData, GraphEdge } from '@/api/graph'

/**
 * Curvature applied to the two directed edges of a bidirectional link pair.
 * ECharts bends the edges on opposite sides, so a larger value keeps both
 * arrows visually separate instead of overlapping into a single line.
 */
export const BIDIRECTIONAL_CURVENESS = 0.18

/** Curvature for a single directed edge (still slightly curved for readability). */
export const UNIDIRECTIONAL_CURVENESS = 0.06

export interface GraphLinkOption {
  source: string
  target: string
  lineStyle: {
    curveness: number
  }
}

function edgeKey(source: string, target: string): string {
  return `${source}\u0000${target}`
}

/**
 * Build ECharts link options. The backend semantics are fixed:
 * source = the note that writes `[[...]]`, target = the referenced note.
 * Links are never reversed here.
 */
export function buildGraphLinks(edges: GraphEdge[]): GraphLinkOption[] {
  const existing = new Set(edges.map((edge) => edgeKey(edge.sourceNoteId, edge.targetNoteId)))
  return edges.map((edge) => {
    const hasReverse =
      edge.sourceNoteId !== edge.targetNoteId &&
      existing.has(edgeKey(edge.targetNoteId, edge.sourceNoteId))
    return {
      source: edge.sourceNoteId,
      target: edge.targetNoteId,
      lineStyle: {
        curveness: hasReverse ? BIDIRECTIONAL_CURVENESS : UNIDIRECTIONAL_CURVENESS,
      },
    }
  })
}

export interface GraphStats {
  /** Every note the API returned, linked or not. */
  nodeCount: number
  /** Directed reference rows returned by the API. */
  edgeCount: number
  /** Notes that neither reference nor are referenced by another note. */
  isolatedCount: number
  /** Size of the biggest group of notes connected through any reference. */
  largestComponentSize: number
  /** Notes taking part in at least one reference. */
  linkedNodeCount: number
}

function parentOf(parent: Map<string, string>, id: string): string {
  return parent.get(id) ?? id
}

function findRoot(parent: Map<string, string>, id: string): string {
  let root = id
  while (parentOf(parent, root) !== root) {
    root = parentOf(parent, root)
  }
  // Path compression keeps repeated lookups cheap on larger graphs.
  let current = id
  while (current !== root) {
    const next = parentOf(parent, current)
    parent.set(current, root)
    current = next
  }
  return root
}

/**
 * Derive the side-panel figures from the graph payload. Nothing here is
 * estimated: the API returns every undeleted note as a node and every link
 * between those notes as an edge, so isolated notes and connected groups can
 * be counted locally. Edges pointing at unknown notes are ignored for the
 * structural figures but still counted in `edgeCount`, which mirrors the
 * header subtitle.
 */
export function computeGraphStats(data: GraphData): GraphStats {
  const nodeIds = data.nodes.map((node) => node.noteId)
  const known = new Set(nodeIds)
  const parent = new Map<string, string>(nodeIds.map((id): [string, string] => [id, id]))
  const linked = new Set<string>()

  for (const edge of data.edges) {
    if (!known.has(edge.sourceNoteId) || !known.has(edge.targetNoteId)) continue
    linked.add(edge.sourceNoteId)
    linked.add(edge.targetNoteId)
    const sourceRoot = findRoot(parent, edge.sourceNoteId)
    const targetRoot = findRoot(parent, edge.targetNoteId)
    if (sourceRoot !== targetRoot) parent.set(sourceRoot, targetRoot)
  }

  const sizes = new Map<string, number>()
  for (const id of nodeIds) {
    const root = findRoot(parent, id)
    sizes.set(root, (sizes.get(root) ?? 0) + 1)
  }

  let largestComponentSize = 0
  for (const size of sizes.values()) {
    if (size > largestComponentSize) largestComponentSize = size
  }

  return {
    nodeCount: nodeIds.length,
    edgeCount: data.edges.length,
    isolatedCount: nodeIds.length - linked.size,
    largestComponentSize,
    linkedNodeCount: linked.size,
  }
}

export interface GraphNodeLinks {
  title: string
  /** Titles of the notes this note references. */
  outgoing: string[]
  /** Titles of the notes that reference this note. */
  incoming: string[]
}

/**
 * Collect the reference titles around one node for the detail card. Returns
 * `null` when the note is not part of the current payload, so a stale
 * selection cannot render an empty card.
 */
export function describeGraphNode(data: GraphData, noteId: string): GraphNodeLinks | null {
  const node = data.nodes.find((item) => item.noteId === noteId)
  if (!node) return null

  const titleById = new Map(data.nodes.map((item) => [item.noteId, item.title]))
  const outgoing: string[] = []
  const incoming: string[] = []
  for (const edge of data.edges) {
    if (edge.sourceNoteId === noteId) {
      const title = titleById.get(edge.targetNoteId)
      if (title !== undefined) outgoing.push(title)
    }
    if (edge.targetNoteId === noteId) {
      const title = titleById.get(edge.sourceNoteId)
      if (title !== undefined) incoming.push(title)
    }
  }

  return { title: node.title, outgoing, incoming }
}

/** Escape user-controlled note titles before putting them into HTML tooltips. */
export function escapeHtml(value: string): string {
  return value
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

export interface GraphTooltipParams {
  dataType?: string
  data?: {
    id?: string
    source?: string
    target?: string
    name?: string
  }
  name?: string
}

/**
 * Build a tooltip that states the direction explicitly instead of relying on
 * arrowheads alone. All titles are escaped because ECharts renders tooltip
 * strings as HTML.
 */
export function formatGraphTooltip(
  params: GraphTooltipParams,
  data: Pick<GraphData, 'nodes'>,
): string {
  if (params.dataType === 'edge') {
    const titleById = new Map(data.nodes.map((node) => [node.noteId, node.title]))
    const source = titleById.get(String(params.data?.source ?? '')) ?? '未知笔记'
    const target = titleById.get(String(params.data?.target ?? '')) ?? '未知笔记'
    return `<strong>引用关系</strong><br/>${escapeHtml(source)} 引用了 ${escapeHtml(target)}`
  }

  const title = params.data?.name ?? params.name ?? ''
  return `<strong>${escapeHtml(title)}</strong>`
}
