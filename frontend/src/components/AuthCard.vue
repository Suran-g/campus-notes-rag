<script setup lang="ts">
// 文件作用：登录 / 注册页共用的卡片外壳，提供画布底色、居中白卡、品牌标、标题、副标题与底部切换链接。
// 所属层次：组件层（两个无外壳路由页面共用）
// 代码逻辑：
// 1. 两个页面各自只提供默认插槽（表单）与 footer 插槽（切换链接），样式全部集中在这里，
//    避免两份 .auth-* 样式副本各自漂移。
// 2. 插槽内容由页面渲染，带的是页面的作用域 id，所以这里统一用 :deep() 命中表单控件与链接。
// 3. 页面使用 .auth-hint / .auth-submit-item / .auth-submit / .auth-sep 四个类名，样式同样由本组件提供。
defineProps<{
  title: string
  subtitle?: string
}>()
</script>

<template>
  <div class="auth-page">
    <section class="auth-card">
      <header class="auth-head">
        <span class="auth-mark" aria-hidden="true">校</span>
        <h1 class="auth-title">{{ title }}</h1>
      </header>
      <p v-if="subtitle" class="auth-subtitle">{{ subtitle }}</p>
      <slot />
      <footer v-if="$slots.footer" class="auth-footer">
        <slot name="footer" />
      </footer>
    </section>
  </div>
</template>

<style scoped>
/*
 * 未登录页面不使用外壳（没有顶栏、图标栏、状态栏），只有画布上的一张居中卡片。
 * 用 min-height 而不是固定高度：视口比卡片矮时文档自然滚动，滚动条仍由 #120 的全局规则隐藏。
 */
.auth-page {
  display: flex;
  align-items: center;
  justify-content: center;
  box-sizing: border-box;
  min-height: 100vh;
  min-height: 100dvh;
  padding: 24px;
  background: var(--cn-canvas);
}

.auth-card {
  box-sizing: border-box;
  width: min(360px, 100%);
  padding: 28px 28px 22px;
  background: var(--cn-surface);
  border-radius: var(--cn-r-xl);
  box-shadow: var(--cn-shadow-lg);
}

.auth-head {
  display: flex;
  gap: 10px;
  align-items: center;
  margin-bottom: 6px;
}

.auth-mark {
  display: grid;
  flex: 0 0 auto;
  place-items: center;
  width: 30px;
  height: 30px;
  font-size: 13px;
  font-weight: 700;
  color: var(--cn-surface);
  background: var(--cn-grad);
  border-radius: var(--cn-r-sm);
}

.auth-title {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  color: var(--cn-ink);
}

.auth-subtitle {
  margin: 2px 0 18px;
  font-size: 12.5px;
  color: var(--cn-ink-3);
}

/* ── 表单：标签与输入框沿用全站 Element Plus 控件，只调标签字号与间距 ── */
.auth-card :deep(.el-form-item__label) {
  padding-bottom: 6px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--cn-ink-2);
}

/*
 * 字段提示写在表单控件下方，独占一行。提示在 .el-form-item__content 里，
 * 校验错误是绝对定位在该容器底部的，所以报错时错误信息落在提示之后，不会盖住提示。
 */
.auth-card :deep(.auth-hint) {
  flex: 0 0 100%;
  width: 100%;
  margin: 6px 0 0;
  font-size: 11.5px;
  line-height: 1.5;
  color: var(--cn-ink-3);
}

.auth-card :deep(.auth-submit-item) {
  margin-bottom: 0;
}

.auth-card :deep(.auth-submit) {
  width: 100%;
}

/* ── 底部切换链接 ── */
.auth-footer {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  justify-content: center;
  margin-top: 16px;
  font-size: 12.5px;
  color: var(--cn-ink-3);
}

.auth-footer :deep(a) {
  font-weight: 600;
  color: var(--cn-blue);
  text-decoration: none;
}

.auth-footer :deep(a:hover) {
  text-decoration: underline;
}

.auth-footer :deep(.auth-sep) {
  color: var(--cn-ink-3);
}

@media (max-width: 480px) {
  .auth-page {
    padding: 16px;
  }

  .auth-card {
    padding: 22px 20px 18px;
  }
}
</style>
