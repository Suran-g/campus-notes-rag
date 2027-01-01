<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted } from 'vue'
import { useRoute } from 'vue-router'

const DEFAULT_TITLE = '页面不存在 · 校园笔记'

const route = useRoute()

// The route table owns the document title; the fallback keeps the tab readable
// when the view is mounted without the catch-all record (for example in tests).
const pageTitle = computed(() => {
  const title = route.meta.title
  return typeof title === 'string' && title.trim() ? title : DEFAULT_TITLE
})

let previousTitle: string | null = null

onMounted(() => {
  if (typeof document === 'undefined') return
  previousTitle = document.title
  document.title = pageTitle.value
})

onBeforeUnmount(() => {
  if (typeof document === 'undefined' || previousTitle === null) return
  // Restore only the title this page replaced. If a newer route already set its
  // own title (e.g. the global afterEach from the title issue), keep that one.
  if (document.title === pageTitle.value) document.title = previousTitle
  previousTitle = null
})
</script>

<template>
  <div class="not-found-page">
    <section class="not-found-card" aria-labelledby="not-found-title">
      <span class="not-found-mark" aria-hidden="true">校</span>
      <p class="not-found-code" aria-hidden="true">404</p>
      <h1 id="not-found-title" class="not-found-title">页面不存在</h1>
      <p class="not-found-desc">
        你访问的地址
        <code class="not-found-path">{{ route.fullPath }}</code>
        不存在，可能是链接写错或页面已移动。
      </p>
      <div class="not-found-actions">
        <RouterLink :to="{ name: 'home' }" class="not-found-button is-primary">
          返回首页
        </RouterLink>
        <RouterLink :to="{ name: 'about' }" class="not-found-button">关于本站</RouterLink>
      </div>
    </section>
  </div>
</template>

<style scoped>
/* 未登录也能到达的独立页：与登录 / 注册 / 匿名关于页一致，画布上居中一张卡片。 */
.not-found-page {
  display: flex;
  align-items: center;
  justify-content: center;
  box-sizing: border-box;
  min-height: 100vh;
  min-height: 100dvh;
  padding: 24px;
  background: var(--cn-canvas);
}

.not-found-card {
  box-sizing: border-box;
  width: min(420px, 100%);
  padding: 30px 28px 26px;
  text-align: center;
  background: var(--cn-surface);
  border-radius: var(--cn-r-xl);
  box-shadow: var(--cn-shadow-lg);
}

.not-found-mark {
  display: inline-grid;
  place-items: center;
  width: 34px;
  height: 34px;
  font-size: 14px;
  font-weight: 700;
  color: var(--cn-surface);
  background: var(--cn-grad);
  border-radius: var(--cn-r-sm);
}

.not-found-code {
  margin: 14px 0 0;
  font-family: var(--cn-mono);
  font-size: 52px;
  font-weight: 700;
  line-height: 1;
  color: var(--cn-blue);
  letter-spacing: 0.04em;
}

.not-found-title {
  margin: 10px 0 0;
  font-size: 20px;
  font-weight: 700;
  color: var(--cn-ink);
}

.not-found-desc {
  margin: 8px 0 0;
  font-size: 12.5px;
  line-height: 1.8;
  color: var(--cn-ink-2);
  overflow-wrap: anywhere;
}

.not-found-path {
  padding: 1px 6px;
  font-family: var(--cn-mono);
  font-size: 12px;
  color: var(--cn-ink);
  word-break: break-all;
  background: var(--cn-surface-2);
  border-radius: var(--cn-r-sm);
}

.not-found-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  justify-content: center;
  margin-top: 20px;
}

.not-found-button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 36px;
  padding: 0 18px;
  font-size: 13px;
  font-weight: 600;
  color: var(--cn-ink-2);
  text-decoration: none;
  background: var(--cn-surface-2);
  border: 1px solid var(--cn-line);
  border-radius: var(--cn-r-pill);
  transition:
    color 0.15s ease,
    background-color 0.15s ease,
    border-color 0.15s ease;
}

.not-found-button:hover {
  color: var(--cn-ink);
  border-color: var(--cn-line-strong);
}

.not-found-button.is-primary {
  color: var(--cn-surface);
  background: var(--cn-blue);
  border-color: var(--cn-blue);
}

.not-found-button.is-primary:hover {
  color: var(--cn-surface);
  background: color-mix(in srgb, var(--cn-blue) 88%, var(--cn-ink));
  border-color: color-mix(in srgb, var(--cn-blue) 88%, var(--cn-ink));
}

.not-found-button:focus-visible {
  outline: 2px solid var(--cn-blue);
  outline-offset: 2px;
}

@media (max-width: 480px) {
  .not-found-page {
    padding: 16px;
  }

  .not-found-card {
    padding: 24px 20px 20px;
  }

  .not-found-code {
    font-size: 44px;
  }

  .not-found-button {
    flex: 1 1 120px;
  }
}
</style>
