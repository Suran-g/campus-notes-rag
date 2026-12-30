<script setup lang="ts">
import AppLayout from '@/components/AppLayout.vue'
import PageHeader from '@/components/PageHeader.vue'

interface Dependency {
  name: string
  version: string
  license: string
  url: string
}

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
</script>

<template>
  <AppLayout>
    <div class="page-shell">
      <PageHeader title="关于校园笔记" subtitle="版本 v0.0.1" />

      <main class="about-content">
        <el-card>
          <template #header>
            <h2>项目简介</h2>
          </template>
          <p>
            基于 RAG 与双向链接笔记的校园个人知识管理系统。当前已实现用户认证、Markdown 笔记、
            文件夹与标签、Obsidian 式文件树、双向链接、知识图谱、RAG 语义检索、AI 问答、
            课程资料管理等模块。
          </p>
          <p class="muted">
            技术栈：Vue 3 + Element Plus + md-editor-v3 + ECharts / Spring Boot 3 + MyBatis-Plus +
            MySQL + JWT。
          </p>
        </el-card>

        <el-card>
          <template #header>
            <h2>开源使用原则</h2>
          </template>
          <p>
            本项目新引入的第三方库优先选择
            <strong>MIT / Apache-2.0 / BSD</strong> 等允许商用、义务少的宽松许可； 不新增 copyleft
            依赖。现有框架依赖保留其原许可证。所有直接依赖的名称、版本、许可证和项目地址
            登记在本页及仓库根目录的 <code>THIRD_PARTY_NOTICES.md</code> 中。
          </p>
          <p class="muted">
            如果你发现遗漏或希望更正声明，请提交
            issue。本页不构成法律意见；分发本项目时请保留各依赖的 LICENSE / NOTICE 文件。
          </p>
        </el-card>

        <el-card>
          <template #header>
            <h2>前端依赖</h2>
          </template>
          <div class="table-wrap">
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
                  <td>{{ dep.name }}</td>
                  <td>{{ dep.version }}</td>
                  <td>{{ dep.license }}</td>
                  <td>
                    <a :href="dep.url" target="_blank" rel="noopener noreferrer">{{ dep.url }}</a>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </el-card>

        <el-card>
          <template #header>
            <h2>后端依赖</h2>
          </template>
          <div class="table-wrap">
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
                  <td>{{ dep.name }}</td>
                  <td>{{ dep.version }}</td>
                  <td>{{ dep.license }}</td>
                  <td>
                    <a :href="dep.url" target="_blank" rel="noopener noreferrer">{{ dep.url }}</a>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </el-card>

        <el-card>
          <template #header>
            <h2>开发与测试依赖</h2>
          </template>
          <div class="table-wrap">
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
                  <td>{{ dep.name }}</td>
                  <td>{{ dep.version }}</td>
                  <td>{{ dep.license }}</td>
                  <td>
                    <a :href="dep.url" target="_blank" rel="noopener noreferrer">{{ dep.url }}</a>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </el-card>
      </main>
    </div>
  </AppLayout>
</template>

<style scoped>
.about-content {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

h2 {
  margin: 0;
  font-size: 16px;
}

p {
  margin: 0 0 8px;
  line-height: 1.7;
}

p:last-child {
  margin-bottom: 0;
}

.muted {
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

code {
  padding: 1px 4px;
  background: var(--el-fill-color-light);
  border-radius: 3px;
}

.table-wrap {
  overflow-x: auto;
}

.license-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}

.license-table th,
.license-table td {
  padding: 8px 10px;
  text-align: left;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.license-table th {
  font-weight: 600;
  color: var(--el-text-color-secondary);
  background: var(--el-fill-color-lighter);
}

.license-table a {
  color: var(--el-color-primary);
  text-decoration: none;
  word-break: break-all;
}
</style>
