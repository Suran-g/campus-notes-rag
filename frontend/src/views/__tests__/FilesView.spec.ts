import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'
import FilesView from '@/views/FilesView.vue'
import { FILE_ALLOWED_EXTENSIONS } from '@/api/files'
import type { FileAsset } from '@/api/files'

const { listFiles, uploadFile, deleteFile, reorderFiles, downloadFile } = vi.hoisted(() => ({
  listFiles: vi.fn(),
  uploadFile: vi.fn(),
  deleteFile: vi.fn(),
  reorderFiles: vi.fn(),
  downloadFile: vi.fn(),
}))

vi.mock('@/api/files', async () => {
  const actual = await vi.importActual<typeof import('@/api/files')>('@/api/files')
  return {
    ...actual,
    listFiles,
    uploadFile,
    deleteFile,
    reorderFiles,
    downloadFile,
  }
})

vi.mock('vue-router', () => ({
  useRouter: () => ({ push: vi.fn() }),
}))

const files: FileAsset[] = [
  {
    fileId: '1',
    name: 'a.pdf',
    contentType: 'application/pdf',
    size: 1024,
    createdAt: '2026-12-01T10:00:00',
  },
  {
    fileId: '2',
    name: 'b.md',
    contentType: 'text/markdown',
    size: 2048,
    createdAt: '2026-12-02T10:00:00',
  },
  {
    fileId: '3',
    name: 'c.png',
    contentType: 'image/png',
    size: 4096,
    createdAt: '2026-12-03T10:00:00',
  },
]

function mountView() {
  return mount(FilesView, {
    global: {
      plugins: [ElementPlus],
      stubs: {
        AppLayout: { template: '<div><slot /></div>' },
      },
    },
  })
}

function rowIds(wrapper: ReturnType<typeof mountView>): string[] {
  return wrapper
    .findAll('li.file-row:not(.file-row-header)')
    .map((row) => row.find('.file-name-text').text())
}

describe('FilesView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    listFiles.mockResolvedValue({ items: files })
  })

  it('renders files in the server order', async () => {
    const wrapper = mountView()
    await flushPromises()

    expect(rowIds(wrapper)).toEqual(['a.pdf', 'b.md', 'c.png'])
    expect(wrapper.find('.sort-hint').exists()).toBe(true)
  })

  it('moves a file with the arrow button and persists the new order', async () => {
    reorderFiles.mockResolvedValue({
      items: [files[1], files[0], files[2]],
    })
    const wrapper = mountView()
    await flushPromises()

    await wrapper.find('button[aria-label="下移 a.pdf"]').trigger('click')
    await flushPromises()

    expect(reorderFiles).toHaveBeenCalledWith(['2', '1', '3'])
    expect(rowIds(wrapper)).toEqual(['b.md', 'a.pdf', 'c.png'])
  })

  it('rolls back the optimistic order when saving fails', async () => {
    reorderFiles.mockRejectedValue(new Error('网络错误'))
    const wrapper = mountView()
    await flushPromises()

    await wrapper.find('button[aria-label="下移 a.pdf"]').trigger('click')
    await flushPromises()

    expect(reorderFiles).toHaveBeenCalledWith(['2', '1', '3'])
    expect(rowIds(wrapper)).toEqual(['a.pdf', 'b.md', 'c.png'])
  })

  it('reorders by dragging a file onto another row', async () => {
    reorderFiles.mockResolvedValue({
      items: [files[1], files[0], files[2]],
    })
    const wrapper = mountView()
    await flushPromises()

    const rows = wrapper.findAll('li.file-row:not(.file-row-header)')
    const dataTransfer = {
      effectAllowed: 'none',
      dropEffect: 'none',
      setData: vi.fn(),
      getData: vi.fn(() => '1'),
    }
    await rows[0]!.find('.drag-handle').trigger('dragstart', { dataTransfer })
    await rows[2]!.trigger('dragover', { dataTransfer })
    expect(rows[2]!.classes()).toContain('is-drag-over')
    await rows[2]!.trigger('drop', { dataTransfer })
    await flushPromises()

    expect(reorderFiles).toHaveBeenCalledWith(['2', '1', '3'])
    expect(rowIds(wrapper)).toEqual(['b.md', 'a.pdf', 'c.png'])
  })

  it('inserts after the target when dropped on its lower half', async () => {
    reorderFiles.mockResolvedValue({
      items: [files[1], files[2], files[0]],
    })
    const wrapper = mountView()
    await flushPromises()

    const rows = wrapper.findAll('li.file-row:not(.file-row-header)')
    const dataTransfer = {
      effectAllowed: 'none',
      dropEffect: 'none',
      setData: vi.fn(),
      getData: vi.fn(() => '1'),
    }
    await rows[0]!.find('.drag-handle').trigger('dragstart', { dataTransfer })
    const target = rows[2]!.element as HTMLElement
    target.getBoundingClientRect = () =>
      ({
        x: 0,
        y: 100,
        top: 100,
        left: 0,
        right: 300,
        bottom: 140,
        width: 300,
        height: 40,
        toJSON: () => ({}),
      }) as DOMRect
    target.dispatchEvent(new MouseEvent('drop', { bubbles: true, cancelable: true, clientY: 135 }))
    await flushPromises()

    expect(reorderFiles).toHaveBeenCalledWith(['2', '3', '1'])
    expect(rowIds(wrapper)).toEqual(['b.md', 'c.png', 'a.pdf'])
  })

  it('moves a file to the end through the tail drop zone', async () => {
    reorderFiles.mockResolvedValue({
      items: [files[1], files[2], files[0]],
    })
    const wrapper = mountView()
    await flushPromises()

    const rows = wrapper.findAll('li.file-row:not(.file-row-header)')
    const dataTransfer = {
      effectAllowed: 'none',
      dropEffect: 'none',
      setData: vi.fn(),
      getData: vi.fn(() => '1'),
    }
    await rows[0]!.find('.drag-handle').trigger('dragstart', { dataTransfer })

    const tail = wrapper.find('.file-drop-tail')
    expect(tail.exists()).toBe(true)
    await tail.trigger('dragover', { dataTransfer })
    expect(tail.classes()).toContain('is-drag-over')
    await tail.trigger('drop', { dataTransfer })
    await flushPromises()

    expect(reorderFiles).toHaveBeenCalledWith(['2', '3', '1'])
    expect(rowIds(wrapper)).toEqual(['b.md', 'c.png', 'a.pdf'])
  })

  it('disables reordering when there is only one file', async () => {
    listFiles.mockResolvedValue({ items: [files[0]] })
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.find('button[aria-label="上移 a.pdf"]').attributes('disabled')).toBeDefined()
    expect(wrapper.find('button[aria-label="下移 a.pdf"]').attributes('disabled')).toBeDefined()
    expect(wrapper.find('.sort-hint').exists()).toBe(false)
  })

  it('fills the side panel from the listed files and the allowed extensions', async () => {
    const wrapper = mountView()
    await flushPromises()

    const side = wrapper.find('.files-side')
    expect(side.findAll('.side-row b').map((value) => value.text())).toEqual(['3 个', '7.0 KB'])
    expect(side.findAll('.ext-chip').map((chip) => chip.text())).toEqual([
      ...FILE_ALLOWED_EXTENSIONS,
    ])
  })

  it('keeps long file names intact with working download and delete actions', async () => {
    const longName = '高等数学第一章笔记.md'
    listFiles.mockResolvedValue({ items: [{ ...files[0]!, name: longName }, files[1]!, files[2]!] })
    downloadFile.mockResolvedValue(undefined)
    const wrapper = mountView()
    await flushPromises()

    const row = wrapper.findAll('li.file-row:not(.file-row-header)')[0]!
    const name = row.find('.file-name-text')
    expect(name.text()).toBe(longName)
    expect(name.attributes('title')).toBe(longName)

    const actions = row.findAll('.col-actions button')
    expect(actions.map((button) => button.text().trim())).toEqual(['下载', '删除'])
    await actions[0]!.trigger('click')
    await flushPromises()

    expect(downloadFile).toHaveBeenCalledWith('1', longName)
  })
})
