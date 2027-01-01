import { describe, expect, it } from 'vitest'
import { buildFolderOptions, resolveFolderParent } from '@/utils/folderOptions'
import type { Folder } from '@/api/notes'

const folders: Folder[] = [
  { folderId: 'f1', parentId: null, name: '生物' },
  { folderId: 'f2', parentId: 'f1', name: '化学' },
  { folderId: 'f3', parentId: 'f2', name: '有机' },
  { folderId: 'f4', parentId: null, name: '化学' },
  { folderId: 'f5', parentId: 'f1', name: '物理' },
]

describe('buildFolderOptions', () => {
  it('flattens folders depth-first with depth and readable paths', () => {
    const options = buildFolderOptions(folders)
    const byId = new Map(options.map((option) => [option.folderId, option]))

    expect(options).toHaveLength(5)
    expect(byId.get('f1')).toMatchObject({ depth: 1, path: '生物', wikiPath: '生物' })
    expect(byId.get('f2')).toMatchObject({
      depth: 2,
      path: '生物 / 化学',
      wikiPath: '生物/化学',
    })
    expect(byId.get('f3')).toMatchObject({
      depth: 3,
      path: '生物 / 化学 / 有机',
      wikiPath: '生物/化学/有机',
    })
    // A root folder with the same name keeps a different path.
    expect(byId.get('f4')).toMatchObject({ depth: 1, path: '化学', wikiPath: '化学' })
  })

  it('orders every child after its parent', () => {
    const options = buildFolderOptions(folders)
    const index = (folderId: string) => options.findIndex((option) => option.folderId === folderId)

    expect(index('f1')).toBeLessThan(index('f2'))
    expect(index('f2')).toBeLessThan(index('f3'))
    expect(index('f1')).toBeLessThan(index('f5'))
  })

  it('treats unknown parents and cycles as roots instead of dropping folders', () => {
    const malformed: Folder[] = [
      { folderId: 'a', parentId: 'missing', name: '孤儿' },
      { folderId: 'b', parentId: 'c', name: '环一' },
      { folderId: 'c', parentId: 'b', name: '环二' },
      { folderId: 'd', parentId: 'd', name: '自引用' },
    ]

    const options = buildFolderOptions(malformed)

    expect(options.map((option) => option.folderId).sort()).toEqual(['a', 'b', 'c', 'd'])
    expect(options.every((option) => option.depth >= 1)).toBe(true)
  })
})

describe('resolveFolderParent', () => {
  it('keeps the preferred folder when it can still take a child', () => {
    expect(resolveFolderParent(folders, 'f1')).toBe('f1')
    expect(resolveFolderParent(folders, 'f2')).toBe('f2')
  })

  it('falls back to the root when there is no preferred folder', () => {
    expect(resolveFolderParent(folders, null)).toBeNull()
    expect(resolveFolderParent(folders, 'unknown')).toBeNull()
  })

  it('walks up to the nearest ancestor when the preferred folder is at the depth limit', () => {
    const deep: Folder[] = [
      { folderId: 'l1', parentId: null, name: '一' },
      { folderId: 'l2', parentId: 'l1', name: '二' },
      { folderId: 'l3', parentId: 'l2', name: '三' },
      { folderId: 'l4', parentId: 'l3', name: '四' },
      { folderId: 'l5', parentId: 'l4', name: '五' },
    ]

    // Depth 5 cannot hold a child, so the dialog starts one level up.
    expect(resolveFolderParent(deep, 'l5')).toBe('l4')
    expect(resolveFolderParent(deep, 'l4')).toBe('l4')
  })
})
