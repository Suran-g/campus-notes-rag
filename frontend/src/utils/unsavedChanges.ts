import { ElMessageBox } from 'element-plus'
import { workspace } from '@/state/workspace'

/**
 * Confirms leaving the current editing context when the note has unsaved changes.
 *
 * Returns true when there is nothing to lose or the user explicitly chooses to
 * discard the edits. Every leave path (route change, logout, command palette
 * new-note/switch) goes through this helper so the wording and behaviour stay
 * consistent.
 */
export async function confirmDiscardUnsaved(action = '离开'): Promise<boolean> {
  if (!workspace.dirty) return true
  try {
    await ElMessageBox.confirm(`当前笔记有未保存修改，确定${action}？`, '未保存的修改', {
      confirmButtonText: '确定',
      cancelButtonText: '取消',
      type: 'warning',
    })
    return true
  } catch {
    return false
  }
}
