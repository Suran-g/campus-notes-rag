<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import AppLayout from '@/components/AppLayout.vue'
import PageHeader from '@/components/PageHeader.vue'
import { useAuthStore } from '@/stores/auth'

interface Dependency {
  name: string
  version: string
  license: string
  url: string
}

interface SectionLink {
  id: string
  label: string
}

interface ArchitectureLayer {
  key: string
  name: string
  stack: string
}

const APP_VERSION = 'v0.0.1'

const workspace = ref<HTMLElement | null>(null)

const auth = useAuthStore()

/*
 * `/about` is the one routed page the login and register screens link to, so it
 * is reachable without a session and must not show the application shell to an
 * anonymous visitor.
 *
 * The router guard already awaits `auth.initialize()` before this view mounts,
 * and `initialize()` is idempotent: it returns early once `initialized` is set
 * and otherwise shares a single in-flight promise. Calling it here therefore
 * adds no second `/auth/me` request — `AppLayout` calls it too — while still
 * resolving the session when the view is mounted without the guard.
 */
onMounted(() => {
  void auth.initialize()
})

/** Anonymous visitors get the standalone page; signed-in users keep the shell. */
const standalone = computed(() => auth.initialized && !auth.isAuthenticated)

const frontendDependencies: Dependency[] = [
  { name: 'Vue', version: '3.5.46', license: 'MIT', url: 'https://github.com/vuejs/core' },
  { name: 'Vue Router', version: '5.5.1', license: 'MIT', url: 'https://github.com/vuejs/router' },
  { name: 'Pinia', version: '4.1.0', license: 'MIT', url: 'https://github.com/vuejs/pinia' },
  {
    name: 'Element Plus',
    version: '2.14.8',
    license: 'MIT',
    url: 'https://github.com/element-plus/element-plus',
  },
  {
    name: 'Element Plus Icons',
    version: '2.3.2',
    license: 'MIT',
    url: 'https://github.com/element-plus/element-plus-icons',
  },
  {
    name: 'md-editor-v3',
    version: '7.1.1',
    license: 'MIT',
    url: 'https://github.com/imzbf/md-editor-v3',
  },
  {
    name: 'markdown-it',
    version: '14.3.3',
    license: 'MIT',
    url: 'https://github.com/markdown-it/markdown-it',
  },
  {
    name: 'markdown-it-footnote',
    version: '4.0.0',
    license: 'MIT',
    url: 'https://github.com/markdown-it/markdown-it-footnote',
  },
  {
    name: 'Mermaid',
    version: '12.4.0',
    license: 'MIT',
    url: 'https://github.com/mermaid-js/mermaid',
  },
  {
    name: 'DOMPurify',
    version: '3.5.0',
    license: 'MPL-2.0 OR Apache-2.0',
    url: 'https://github.com/cure53/DOMPurify',
  },
  {
    name: 'Apache ECharts',
    version: '6.1.0',
    license: 'Apache-2.0',
    url: 'https://github.com/apache/echarts',
  },
  { name: 'axios', version: '1.21.1', license: 'MIT', url: 'https://github.com/axios/axios' },
]

const devDependencies: Dependency[] = [
  { name: 'Vite', version: '8.3.8', license: 'MIT', url: 'https://github.com/vitejs/vite' },
  {
    name: 'TypeScript',
    version: '6.0.3',
    license: 'Apache-2.0',
    url: 'https://github.com/microsoft/TypeScript',
  },
  {
    name: 'Vitest',
    version: '4.1.12',
    license: 'MIT',
    url: 'https://github.com/vitest-dev/vitest',
  },
  { name: 'jsdom', version: '30.1.3', license: 'MIT', url: 'https://github.com/jsdom/jsdom' },
  {
    name: 'Vue Test Utils',
    version: '2.6.0',
    license: 'MIT',
    url: 'https://github.com/vuejs/test-utils',
  },
  {
    name: '@vitejs/plugin-vue',
    version: '6.0.11',
    license: 'MIT',
    url: 'https://github.com/vitejs/vite-plugin-vue',
  },
  {
    name: 'vite-plugin-vue-devtools',
    version: '8.2.1',
    license: 'MIT',
    url: 'https://github.com/vuejs/devtools',
  },
  {
    name: 'vue-tsc',
    version: '3.3.14',
    license: 'MIT',
    url: 'https://github.com/vuejs/language-tools',
  },
  {
    name: '@types/node',
    version: '24.19.2',
    license: 'MIT',
    url: 'https://github.com/DefinitelyTyped/DefinitelyTyped',
  },
  {
    name: '@types/jsdom',
    version: '30.0.0',
    license: 'MIT',
    url: 'https://github.com/DefinitelyTyped/DefinitelyTyped',
  },
  {
    name: '@tsconfig/node24',
    version: '24.0.6',
    license: 'MIT',
    url: 'https://github.com/tsconfig/bases',
  },
  {
    name: '@vue/tsconfig',
    version: '0.9.1',
    license: 'MIT',
    url: 'https://github.com/vuejs/tsconfig',
  },
  {
    name: 'npm-run-all2',
    version: '9.1.0',
    license: 'MIT',
    url: 'https://github.com/bcomnes/npm-run-all2',
  },
  {
    name: 'Prettier',
    version: '3.9.6',
    license: 'MIT',
    url: 'https://github.com/prettier/prettier',
  },
  {
    name: 'Spring Boot Test',
    version: '3.5.16',
    license: 'Apache-2.0',
    url: 'https://github.com/spring-projects/spring-boot',
  },
  {
    name: 'Spring Security Test',
    version: '6.5.11',
    license: 'Apache-2.0',
    url: 'https://github.com/spring-projects/spring-security',
  },
]

const backendDependencies: Dependency[] = [
  {
    name: 'Spring Boot',
    version: '3.5.16',
    license: 'Apache-2.0',
    url: 'https://github.com/spring-projects/spring-boot',
  },
  {
    name: 'Spring Security',
    version: '6.5.11',
    license: 'Apache-2.0',
    url: 'https://github.com/spring-projects/spring-security',
  },
  {
    name: 'EasyCaptcha',
    version: '1.6.2',
    license: 'Apache-2.0',
    url: 'https://github.com/whvcse/EasyCaptcha',
  },
  {
    name: 'MyBatis-Plus',
    version: '3.5.12',
    license: 'Apache-2.0',
    url: 'https://github.com/baomidou/mybatis-plus',
  },
  {
    name: 'Flyway',
    version: '11.7.2',
    license: 'Apache-2.0',
    url: 'https://github.com/flyway/flyway',
  },
  { name: 'JJWT', version: '0.12.6', license: 'Apache-2.0', url: 'https://github.com/jwtk/jjwt' },
  {
    name: 'MySQL Connector/J',
    version: '9.7.0',
    license: 'GPL-2.0 with FOSS exception',
    url: 'https://github.com/mysql/mysql-connector-j',
  },
  {
    name: 'Lombok',
    version: '1.18.x',
    license: 'MIT',
    url: 'https://github.com/projectlombok/lombok',
  },
  {
    name: 'MySQL Server',
    version: '8.0',
    license: 'GPL-2.0',
    url: 'https://github.com/mysql/mysql-server',
  },
]

/*
 * The table of contents only lists the blocks this page really renders, and the
 * side panel carries no link section: the page has no repository, documentation
 * or issue entry, and the only links it does have are the per-dependency
 * project pages already listed in the tables below.
 */
const sections: SectionLink[] = [
  { id: 'about-version', label: '版本信息' },
  { id: 'about-intro', label: '项目简介' },
  { id: 'about-policy', label: '开源使用原则' },
  { id: 'about-architecture', label: '架构' },
  { id: 'about-dependencies', label: '依赖与许可' },
]

/* The two cards restate the stack sentence of the project summary, split at its own "/" separator. */
const architectureLayers: ArchitectureLayer[] = [
  { key: 'frontend', name: '前端', stack: 'Vue 3 + Element Plus + md-editor-v3 + ECharts' },
  { key: 'backend', name: '后端', stack: 'Spring Boot 3 + MyBatis-Plus + MySQL + JWT' },
]

function jumpTo(id: string) {
  const target = workspace.value?.querySelector<HTMLElement>(`#${id}`)
  if (target && typeof target.scrollIntoView === 'function') {
    target.scrollIntoView({ behavior: 'smooth', block: 'start' })
  }
}
</script>

<template>
  <!--
    Nothing renders until the session is known, so the shell can never appear to
    an anonymous visitor: they get the standalone page below instead.
  -->
  <component
    :is="standalone ? 'div' : AppLayout"
    v-if="auth.initialized"
    :class="standalone ? 'about-standalone' : undefined"
    :fluid="standalone ? undefined : true"
  >
    <!--
      The standalone page has no application shell, so it carries its own way
      back to the auth screens. The login page links here, and this is the
      return path.
    -->
    <nav v-if="standalone" class="about-standalone-nav" aria-label="匿名关于页导航">
      <RouterLink :to="{ name: 'login' }" class="about-standalone-link is-primary">
        返回登录
      </RouterLink>
      <RouterLink :to="{ name: 'register' }" class="about-standalone-link">注册</RouterLink>
    </nav>

    <div ref="workspace" class="about-workspace" :class="{ 'is-standalone': standalone }">
      <section class="about-main">
        <div class="about-head">
          <PageHeader title="关于校园笔记" :subtitle="`版本 ${APP_VERSION}`" />
        </div>

        <div class="about-body">
          <div class="about-fixed">
            <section id="about-version" class="about-section">
              <h2 class="section-label">版本信息</h2>
              <div class="version-grid">
                <div class="stat-card">
                  <span class="stat-label">版本</span>
                  <b class="stat-value">{{ APP_VERSION }}</b>
                </div>
              </div>
            </section>

            <div class="about-columns">
              <section id="about-intro" class="about-section">
                <h2 class="section-title">项目简介</h2>
                <p>
                  基于 RAG 与双向链接笔记的校园个人知识管理系统。当前已实现用户认证、Markdown 笔记、
                  文件夹与标签、Obsidian 式文件树、双向链接、知识图谱、RAG 语义检索、AI 问答、
                  课程资料管理等模块。
                </p>
                <p class="muted">
                  技术栈：Vue 3 + Element Plus + md-editor-v3 + ECharts / Spring Boot 3 +
                  MyBatis-Plus + MySQL + JWT。
                </p>
              </section>

              <section id="about-policy" class="about-section">
                <h2 class="section-title">开源使用原则</h2>
                <p>
                  本项目新引入的第三方库优先选择
                  <strong>MIT / Apache-2.0 / BSD</strong> 等允许商用、义务少的宽松许可； 不新增
                  copyleft
                  依赖。现有框架依赖保留其原许可证。所有直接依赖的名称、版本、许可证和项目地址
                  登记在本页及仓库根目录的 <code>THIRD_PARTY_NOTICES.md</code> 中。
                </p>
                <p class="muted">
                  如果你发现遗漏或希望更正声明，请提交
                  issue。本页不构成法律意见；分发本项目时请保留各依赖的 LICENSE / NOTICE 文件。
                </p>
              </section>
            </div>

            <section id="about-architecture" class="about-section">
              <h2 class="section-label">架构</h2>
              <div class="arch-grid">
                <div v-for="layer in architectureLayers" :key="layer.key" class="arch-card">
                  <b>{{ layer.name }}</b>
                  <p>{{ layer.stack }}</p>
                </div>
              </div>
            </section>
          </div>

          <div class="about-deps">
            <h2 id="about-dependencies" class="section-label">依赖与许可</h2>

            <section class="dep-group">
              <h3 class="dep-title">前端依赖</h3>
              <table class="license-table">
                <thead>
                  <tr>
                    <th>项目</th>
                    <th>版本</th>
                    <th>许可证</th>
                    <th>地址</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="dep in frontendDependencies" :key="dep.name">
                    <td class="name">{{ dep.name }}</td>
                    <td class="mono">{{ dep.version }}</td>
                    <td>{{ dep.license }}</td>
                    <td>
                      <a :href="dep.url" target="_blank" rel="noopener noreferrer">{{ dep.url }}</a>
                    </td>
                  </tr>
                </tbody>
              </table>
            </section>

            <section class="dep-group">
              <h3 class="dep-title">后端依赖</h3>
              <table class="license-table">
                <thead>
                  <tr>
                    <th>项目</th>
                    <th>版本</th>
                    <th>许可证</th>
                    <th>地址</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="dep in backendDependencies" :key="dep.name">
                    <td class="name">{{ dep.name }}</td>
                    <td class="mono">{{ dep.version }}</td>
                    <td>{{ dep.license }}</td>
                    <td>
                      <a :href="dep.url" target="_blank" rel="noopener noreferrer">{{ dep.url }}</a>
                    </td>
                  </tr>
                </tbody>
              </table>
            </section>

            <section class="dep-group">
              <h3 class="dep-title">开发与测试依赖</h3>
              <table class="license-table">
                <thead>
                  <tr>
                    <th>项目</th>
                    <th>版本</th>
                    <th>许可证</th>
                    <th>地址</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="dep in devDependencies" :key="dep.name">
                    <td class="name">{{ dep.name }}</td>
                    <td class="mono">{{ dep.version }}</td>
                    <td>{{ dep.license }}</td>
                    <td>
                      <a :href="dep.url" target="_blank" rel="noopener noreferrer">{{ dep.url }}</a>
                    </td>
                  </tr>
                </tbody>
              </table>
            </section>
          </div>
        </div>
      </section>

      <aside v-if="!standalone" class="about-side">
        <section>
          <h4>目录</h4>
          <ol class="toc">
            <li v-for="section in sections" :key="section.id">
              <button type="button" class="toc-link" @click="jumpTo(section.id)">
                {{ section.label }}
              </button>
            </li>
          </ol>
        </section>

        <section>
          <h4>许可</h4>
          <p class="side-note">
            本项目新引入的第三方库优先选择 MIT / Apache-2.0 / BSD
            等允许商用、义务少的宽松许可；不新增 copyleft 依赖。
          </p>
          <p class="side-note">
            所有直接依赖的名称、版本、许可证和项目地址登记在本页及仓库根目录的
            THIRD_PARTY_NOTICES.md 中。
          </p>
        </section>
      </aside>
    </div>
  </component>
</template>

<style scoped>
.about-workspace {
  display: grid;
  flex: 1 1 auto;
  grid-template-columns: minmax(0, 1fr) clamp(200px, 22vw, 268px);
  gap: 8px;
  min-height: 0;
  overflow: hidden;
}

.about-main,
.about-side {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  background: var(--cn-surface);
  border-radius: var(--cn-r-lg);
  box-shadow: var(--cn-shadow);
}

/* ── 主区：标题 + 版本信息 + 简介 / 原则 + 架构 + 依赖与许可表 ── */
.about-head {
  flex: 0 0 auto;
  padding: 16px 20px 12px;
}

.about-body {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 12px;
  min-height: 0;
  padding: 0 20px 16px;
  overflow: hidden;
}

.about-fixed {
  display: flex;
  flex: 0 0 auto;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
}

.about-section {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.about-columns {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.section-label {
  margin: 0;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--cn-ink-3);
}

.section-title {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--cn-ink);
}

.about-section > p {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.7;
  color: var(--cn-ink-2);
}

.about-section > p.muted {
  font-size: 12px;
  color: var(--cn-ink-3);
}

.about-section strong {
  font-weight: 600;
  color: var(--cn-ink);
}

.about-section code {
  padding: 1px 4px;
  font-family: var(--cn-mono);
  font-size: 11.5px;
  background: var(--cn-surface-3);
  border-radius: 4px;
}

/* ── 版本信息 ── */
.version-grid {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.stat-card {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 168px;
  padding: 10px 12px;
  background: var(--cn-surface-2);
  border-radius: var(--cn-r-md);
}

.stat-label {
  font-size: 11.5px;
  color: var(--cn-ink-3);
}

.stat-value {
  font-size: 18px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  color: var(--cn-ink);
}

/* ── 架构 ── */
.arch-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 8px;
}

.arch-card {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px 12px;
  background: var(--cn-surface-2);
  border-radius: var(--cn-r-md);
}

.arch-card b {
  font-size: 13px;
  font-weight: 600;
  color: var(--cn-ink);
}

.arch-card p {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--cn-ink-3);
}

/* ── 依赖与许可 ── */
/*
 * The dependency list is the only scrolling box of the page: the three tables
 * carry 37 rows, far more than any viewport shows at once, so the box takes the
 * height the fixed blocks above leave over. `overflow-x: hidden` keeps long
 * project URLs from turning the tables into a horizontally draggable area.
 */
.about-deps {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 12px;
  min-height: 0;
  overflow-x: hidden;
  overflow-y: auto;
}

.dep-group {
  display: flex;
  /*
   * 窄屏下表格的最小内容宽度会超过可用宽度（未登录独立页在 320px 只有 260px），
   * 由表格所在的分组自己横向滚动；页面与内容区仍然零横向滚动，长链接不会被裁掉。
   * 分组不参与收缩（flex: 0 0 auto）：overflow-x 会把纵向一并变成滚动容器，
   * 收缩后每个分组各自滚动，依赖列表就不再是页面里唯一的纵向滚动盒。
   */
  flex: 0 0 auto;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
  overflow-x: auto;
}

.dep-title {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--cn-ink);
}

.license-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12.5px;
}

.license-table th {
  padding: 0 16px 8px 0;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.06em;
  color: var(--cn-ink-3);
  text-align: left;
}

.license-table td {
  padding: 7px 16px 7px 0;
  color: var(--cn-ink-2);
  border-top: 1px solid var(--cn-line);
}

.license-table th:last-child,
.license-table td:last-child {
  padding-right: 0;
}

.license-table td.name {
  font-weight: 600;
  color: var(--cn-ink);
}

.license-table td.mono {
  font-family: var(--cn-mono);
  font-size: 11.5px;
}

.license-table a {
  color: var(--cn-blue);
  text-decoration: none;
  word-break: break-all;
}

.license-table a:hover {
  text-decoration: underline;
}

/* ── 右侧栏：目录 / 许可 ── */
.about-side {
  gap: 18px;
  padding: 16px;
  overflow-y: auto;
  font-size: 12px;
  color: var(--cn-ink-2);
}

.about-side h4 {
  margin: 0 0 8px;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--cn-ink-3);
}

.toc {
  display: flex;
  flex-direction: column;
  gap: 5px;
  margin: 0;
  padding-left: 1.5em;
}

.toc-link {
  padding: 0;
  font: inherit;
  color: var(--cn-ink-2);
  text-align: left;
  cursor: pointer;
  background: transparent;
  border: 0;
}

.toc-link:hover {
  color: var(--cn-blue);
}

.side-note {
  margin: 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--cn-ink-3);
}

.side-note + .side-note {
  margin-top: 6px;
}

/* 窄屏：与笔记页、图谱页、搜索页、问答页、资料页、设置页一致直接隐藏侧栏 */
@media (max-width: 1180px) {
  .about-workspace {
    grid-template-columns: minmax(0, 1fr);
  }

  .about-side {
    display: none;
  }
}

@media (max-width: 700px) {
  .about-head {
    padding: 12px 14px 8px;
  }

  .about-body {
    padding: 0 14px 14px;
  }

  .about-columns {
    grid-template-columns: minmax(0, 1fr);
  }
}

/*
 * 窄屏兜底：与下面的矮视口兜底是同一组声明。窄屏下固定区（版本信息 / 简介 / 原则 / 架构）
 * 不收缩，依赖列表能分到的可视高度只剩几行（实测 390×844 约 60px、320×900 约 14px），
 * 几乎无法滚动；而文档本身不滚动（外壳是 100dvh + overflow: hidden）。因此窄屏改为整个
 * 主区内容滚动、依赖列表不再单独滚动，保证 37 行依赖全部可达。
 *
 * 声明与 `max-height: 700px` 兜底逐条相同：宽度与高度同时 ≤700px 时两条规则同时生效，
 * 但属性值一致，页面里仍然只有 `.about-body` 一个纵向滚动容器，不会出现两层滚动。
 * 未登录独立页不受影响：`.about-workspace.is-standalone` 的规则选择器更具体，仍然胜出。
 */
@media (max-width: 700px) {
  .about-body {
    overflow-y: auto;
  }

  .about-deps {
    flex: 0 0 auto;
    overflow: visible;
  }
}

/*
 * 矮视口兜底：与设置页一致。视口高度低于 700px 时，主区留给依赖列表的高度只剩
 * 几行，固定区（版本信息 / 简介 / 原则 / 架构）在更矮的视口下还会超出主区可用高度
 * 并被裁掉。此时改为整个主区内容滚动、依赖列表不再单独滚动，保证每一段内容都能读到；
 * 常规高度下仍然只有依赖列表一处滚动，外壳与顶栏 / 状态栏依然钉住。
 */
@media (max-height: 700px) {
  .about-body {
    overflow-y: auto;
  }

  .about-deps {
    flex: 0 0 auto;
    overflow: visible;
  }
}

/*
 * ── 未登录：独立页面 ──
 *
 * `/about` 是登录 / 注册页底部的链接，未登录时不能把应用外壳暴露给匿名访客：没有顶栏、
 * 图标栏、命令面板入口与状态栏，也没有侧栏（目录 / 许可）。页面沿用登录卡片的视觉语言
 * —— 画布底色 + 一张圆角阴影白卡 —— 并让文档本身滚动，所以全局的滚动条自动隐藏规则
 * （`styles/app.css` + `installAutoHideScrollbars()`）同样作用于页面滚动条。
 * 内容与登录后完全一致，只是没有侧栏。
 */
.about-standalone {
  box-sizing: border-box;
  min-height: 100dvh;
  padding: 32px 16px 48px;
  background: var(--cn-canvas);
}

/* 匿名页没有应用外壳，页头只保留返回登录 / 注册两个入口。 */
.about-standalone-nav {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  justify-content: flex-end;
  max-width: 960px;
  margin: 0 auto 12px;
}

.about-standalone-link {
  box-sizing: border-box;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 36px;
  padding: 0 14px;
  font-size: 13px;
  font-weight: 600;
  color: var(--cn-ink-2);
  text-decoration: none;
  background: var(--cn-surface);
  border: 1px solid var(--cn-line);
  border-radius: var(--cn-r-pill);
}

.about-standalone-link:hover {
  color: var(--cn-blue);
  border-color: var(--cn-line-strong);
}

.about-standalone-link.is-primary {
  color: #fff;
  background: var(--cn-grad);
  border-color: transparent;
}

.about-standalone-link.is-primary:hover {
  color: #fff;
}

.about-workspace.is-standalone {
  display: block;
  max-width: 960px;
  margin: 0 auto;
  overflow: visible;
}

/* 白卡随内容撑开、由文档滚动：页面里不再有任何内部滚动容器。 */
.about-workspace.is-standalone .about-body,
.about-workspace.is-standalone .about-deps {
  overflow: visible;
}

.about-workspace.is-standalone .about-deps {
  flex: 0 0 auto;
}
</style>
