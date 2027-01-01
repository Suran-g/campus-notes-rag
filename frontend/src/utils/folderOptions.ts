import type { Folder } from '@/api/notes'

/** Mirrors the backend's `FolderService.MAX_DEPTH` (root folders are depth 1). */
export const MAX_FOLDER_DEPTH = 5

export interface FolderOption {
  folderId: string
  name: string
  parentId: string | null
  /** Root folders are depth 1, matching the backend's folder depth limit. */
  depth: number
  /** Human-readable path, e.g. `生物 / 化学`. */
  path: string
  /** Folder path as written inside a wiki link, e.g. `生物/化学`. */
  wikiPath: string
}

function compareByName(a: Folder, b: Folder): number {
  return a.name.localeCompare(b.name, 'zh-CN') || a.folderId.localeCompare(b.folderId)
}

/**
 * Flattens the folder hierarchy into a depth-first, name-sorted list. Each
 * option carries its full path so two folders with the same name can be told
 * apart, and so pickers can show the real hierarchy without a tree component.
 *
 * Unknown parents and cycles are treated as roots (defensive: the backend
 * rejects both, but stale or malformed client data must not drop folders).
 */
export function buildFolderOptions(folders: Folder[]): FolderOption[] {
  const byId = new Map(folders.map((folder) => [folder.folderId, folder]))
  const childrenByParent = new Map<string | null, Folder[]>()

  for (const folder of folders) {
    // A self-parent or a missing parent cannot be attached to a real branch.
    const parentId =
      folder.parentId && folder.parentId !== folder.folderId && byId.has(folder.parentId)
        ? folder.parentId
        : null
    const siblings = childrenByParent.get(parentId)
    if (siblings) siblings.push(folder)
    else childrenByParent.set(parentId, [folder])
  }
  for (const siblings of childrenByParent.values()) siblings.sort(compareByName)

  const options: FolderOption[] = []
  const visited = new Set<string>()

  function visit(folder: Folder, depth: number, parentPath: string, wikiParentPath: string) {
    if (visited.has(folder.folderId)) return
    visited.add(folder.folderId)
    const path = parentPath ? `${parentPath} / ${folder.name}` : folder.name
    const wikiPath = wikiParentPath ? `${wikiParentPath}/${folder.name}` : folder.name
    options.push({
      folderId: folder.folderId,
      name: folder.name,
      parentId: folder.parentId,
      depth,
      path,
      wikiPath,
    })
    for (const child of childrenByParent.get(folder.folderId) ?? []) {
      visit(child, depth + 1, path, wikiPath)
    }
  }

  for (const root of childrenByParent.get(null) ?? []) visit(root, 1, '', '')

  // Folders left unvisited belong to a parent cycle; surface them as roots so
  // they remain selectable instead of silently disappearing from the picker.
  const leftovers = [...folders].filter((folder) => !visited.has(folder.folderId)).sort(compareByName)
  for (const folder of leftovers) visit(folder, 1, '', '')

  return options
}

/**
 * Picks the parent folder for a new folder: the preferred folder (current
 * folder filter, then the open note's folder) unless it is already at the
 * depth limit, in which case its nearest ancestor that can still take a child
 * is used. Returns null (root) when no such ancestor exists.
 */
export function resolveFolderParent(folders: Folder[], preferredFolderId: string | null): string | null {
  if (!preferredFolderId) return null
  const options = buildFolderOptions(folders)
  const byId = new Map(options.map((option) => [option.folderId, option]))
  let current = byId.get(preferredFolderId) ?? null
  while (current) {
    if (current.depth < MAX_FOLDER_DEPTH) return current.folderId
    current = current.parentId ? (byId.get(current.parentId) ?? null) : null
  }
  return null
}
