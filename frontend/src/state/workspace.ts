import { reactive } from 'vue'

/**
 * 页面与外壳（AppLayout）之间共享的轻量状态。
 * 面包屑由页面填充，编辑器脏标记由笔记页同步，状态栏与面包屑在 AppLayout 中读取。
 */
export const workspace = reactive({
  trail: [] as string[],
  dirty: false,
})
