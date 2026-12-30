<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { InfoFilled, WarningFilled } from '@element-plus/icons-vue'
import { clearAiSettings, getAiSettings, testAiSettings, updateAiSettings } from '@/api/ai'
import type { AiSettings } from '@/api/ai'
import { toErrorMessage } from '@/utils/errors'

const settings = ref<AiSettings | null>(null)
const loading = ref(true)
const saving = ref(false)
const testing = ref(false)
const clearing = ref(false)
const error = ref<string | null>(null)
const testResult = ref<{ type: 'success' | 'error'; message: string } | null>(null)

const form = reactive({
  provider: 'deepseek',
  baseUrl: '',
  model: '',
  apiKey: '',
  clearApiKey: false,
})

const providerOptions = computed(() => {
  const base = ['deepseek', 'glm']
  const current = settings.value?.provider
  return current && !base.includes(current) ? [current, ...base] : base
})

function sourceLabel(source: AiSettings['apiKeySource']): string {
  if (source === 'runtime') return '在线配置'
  if (source === 'environment') return '环境变量'
  return '未配置'
}

function applySettings(next: AiSettings) {
  settings.value = next
  form.provider = next.provider
  form.baseUrl = next.baseUrl
  form.model = next.model
  form.apiKey = ''
  form.clearApiKey = false
  error.value = null
}

async function loadSettings() {
  loading.value = true
  error.value = null
  try {
    applySettings(await getAiSettings())
  } catch (loadError) {
    error.value = toErrorMessage(loadError, '操作失败，请稍后重试')
  } finally {
    loading.value = false
  }
}

function validateForm(): string | null {
  if (!form.provider.trim()) return '请选择提供方'
  if (!form.baseUrl.trim()) return '请输入服务地址'
  if (!form.model.trim()) return '请输入模型名称'
  if (form.apiKey.trim() && form.clearApiKey) return '不能同时填写并清除 API Key'
  return null
}

async function handleSave() {
  if (saving.value) return
  const validationError = validateForm()
  if (validationError) {
    ElMessage.error(validationError)
    return
  }
  saving.value = true
  testResult.value = null
  try {
    const payload = {
      provider: form.provider.trim(),
      baseUrl: form.baseUrl.trim(),
      model: form.model.trim(),
      ...(form.apiKey.trim() ? { apiKey: form.apiKey.trim() } : {}),
      ...(form.clearApiKey ? { clearApiKey: true } : {}),
    }
    applySettings(await updateAiSettings(payload))
    ElMessage.success('AI 配置已保存并立即生效')
  } catch (saveError) {
    ElMessage.error(toErrorMessage(saveError, '操作失败，请稍后重试'))
  } finally {
    saving.value = false
  }
}

async function handleTest() {
  if (testing.value) return
  const validationError = validateForm()
  if (validationError) {
    ElMessage.error(validationError)
    return
  }
  if (settings.value && !settings.value.configured && !form.apiKey.trim()) {
    testResult.value = { type: 'error', message: '请先填写 API Key，或保存配置后再测试连接。' }
    return
  }
  testing.value = true
  testResult.value = null
  try {
    await testAiSettings({
      provider: form.provider.trim(),
      baseUrl: form.baseUrl.trim(),
      model: form.model.trim(),
      ...(form.apiKey.trim() ? { apiKey: form.apiKey.trim() } : {}),
    })
    testResult.value = { type: 'success', message: '连接成功，模型已响应。' }
  } catch (testError) {
    testResult.value = { type: 'error', message: toErrorMessage(testError, '操作失败，请稍后重试') }
  } finally {
    testing.value = false
  }
}

async function handleClearOverride() {
  if (clearing.value) return
  try {
    await ElMessageBox.confirm(
      '将删除在线保存的 AI 配置（包括在线 API Key），改用后端环境变量/默认值。确定继续？',
      '恢复环境变量配置',
      {
        confirmButtonText: '恢复',
        cancelButtonText: '取消',
        type: 'warning',
      },
    )
  } catch {
    return
  }
  clearing.value = true
  try {
    applySettings(await clearAiSettings())
    testResult.value = null
    ElMessage.success('已恢复环境变量配置')
  } catch (clearError) {
    ElMessage.error(toErrorMessage(clearError, '操作失败，请稍后重试'))
  } finally {
    clearing.value = false
  }
}

watch(
  () => form.apiKey,
  (value) => {
    if (value.trim()) form.clearApiKey = false
  },
)
watch(
  () => form.clearApiKey,
  (value) => {
    if (value) form.apiKey = ''
  },
)

onMounted(loadSettings)
</script>

<template>
  <section class="ai-config">
    <div class="block-head">
      <h2 class="block-title">AI 配置</h2>
      <span v-if="settings" class="tag" :class="settings.runtimeOverride ? 'is-amber' : 'is-blue'">
        {{ settings.runtimeOverride ? '在线覆盖生效' : '使用环境变量' }}
      </span>
    </div>

    <div v-if="error && !settings" class="settings-state">
      <el-empty :description="`AI 配置加载失败：${error}`">
        <el-button type="primary" @click="loadSettings">重试</el-button>
      </el-empty>
    </div>
    <div v-else v-loading="loading" class="ai-config-body">
      <template v-if="settings">
        <div v-if="!settings.canEdit" class="ai-readonly">
          <dl class="config-list">
            <div class="config-row">
              <dt>提供方</dt>
              <dd :title="settings.provider">{{ settings.provider }}</dd>
            </div>
            <div class="config-row">
              <dt>服务地址</dt>
              <dd :title="settings.baseUrl">
                {{ settings.baseUrl || (settings.configured ? '已配置（地址仅管理员可见）' : '—') }}
              </dd>
            </div>
            <div class="config-row">
              <dt>模型</dt>
              <dd :title="settings.model">{{ settings.model }}</dd>
            </div>
            <div class="config-row">
              <dt>配置状态</dt>
              <dd>
                <span class="tag" :class="settings.configured ? 'is-green' : 'is-amber'">
                  {{ settings.configured ? '已配置' : '未配置' }}
                </span>
              </dd>
            </div>
            <div class="config-row">
              <dt>API Key 来源</dt>
              <dd>{{ sourceLabel(settings.apiKeySource) }}</dd>
            </div>
            <div class="config-row">
              <dt>API Key</dt>
              <dd>{{ settings.configured ? settings.apiKeyMasked : '—' }}</dd>
            </div>
          </dl>
          <p class="config-hint is-info">
            <el-icon class="hint-icon"><InfoFilled /></el-icon>
            <span class="hint-text">
              <b>AI 配置由管理员统一管理</b>
              当前账号可以查看生效配置，但不能在线修改。请管理员在设置页修改，或由运维通过环境变量配置。
            </span>
          </p>
        </div>

        <el-form v-else class="ai-form" label-position="top" @submit.prevent="handleSave">
          <el-form-item class="ai-field" label="提供方">
            <el-select v-model="form.provider" class="provider-select" aria-label="AI 提供方">
              <el-option
                v-for="provider in providerOptions"
                :key="provider"
                :label="
                  provider === 'glm'
                    ? '智谱 GLM (glm)'
                    : provider === 'deepseek'
                      ? 'DeepSeek (deepseek)'
                      : provider
                "
                :value="provider"
              />
            </el-select>
          </el-form-item>
          <el-form-item class="ai-field" label="服务地址 (baseUrl)">
            <el-input
              v-model.trim="form.baseUrl"
              data-testid="ai-base-url"
              placeholder="https://api.deepseek.com"
              autocomplete="off"
            />
          </el-form-item>
          <el-form-item class="ai-field" label="模型 (model)">
            <el-input
              v-model.trim="form.model"
              data-testid="ai-model"
              placeholder="deepseek-chat"
              autocomplete="off"
            />
          </el-form-item>
          <el-form-item class="ai-field" label="API Key">
            <el-input
              v-model="form.apiKey"
              data-testid="ai-api-key"
              type="password"
              show-password
              autocomplete="new-password"
              :placeholder="
                settings.configured
                  ? `已配置 ${settings.apiKeyMasked}（留空表示不修改）`
                  : '请输入 API Key'
              "
            />
          </el-form-item>
          <p class="key-hint ai-span">
            Key 仅以 AES-GCM
            密文保存在服务端，页面不会回显完整值；修改服务地址的协议、主机或端口时需重新填写 API Key
            或勾选清除在线 Key。
          </p>
          <div class="ai-actions ai-span">
            <el-button type="primary" :loading="saving" @click="handleSave">保存配置</el-button>
            <el-button :loading="testing" @click="handleTest">测试连接</el-button>
            <el-button
              v-if="settings.runtimeOverride"
              type="danger"
              plain
              :loading="clearing"
              @click="handleClearOverride"
            >
              恢复环境变量配置
            </el-button>
            <el-checkbox
              v-if="settings.apiKeySource === 'runtime'"
              v-model="form.clearApiKey"
              class="ai-clear-key"
            >
              清除在线保存的 API Key（回退环境变量）
            </el-checkbox>
          </div>
          <div
            v-if="testResult"
            class="test-result ai-span"
            :class="`is-${testResult.type}`"
            role="status"
          >
            {{ testResult.message }}
          </div>
          <p class="ai-config-hint ai-span">
            保存后立即生效，无需重启；在线配置仅支持公网 HTTPS
            地址，优先于环境变量。恢复环境变量会删除在线覆盖（包括在线 API Key）。
          </p>
        </el-form>

        <p v-if="settings && !settings.configured" class="config-hint is-warn">
          <el-icon class="hint-icon"><WarningFilled /></el-icon>
          <span class="hint-text">
            <b>AI 服务尚未配置</b>
            {{
              settings?.canEdit
                ? '请在下方填写并保存 API Key，或在服务端环境变量中配置 AI_API_KEY / DEEPSEEK_API_KEY / GLM_API_KEY。'
                : '请管理员在设置页填写并保存 API Key，或在服务端环境变量中配置 AI_API_KEY / DEEPSEEK_API_KEY / GLM_API_KEY。'
            }}
          </span>
        </p>
      </template>
    </div>
  </section>
</template>

<style scoped>
.ai-config {
  display: flex;
  flex: 0 0 auto;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.block-head {
  display: flex;
  gap: 8px;
  align-items: center;
  min-width: 0;
}

.block-title {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--cn-ink);
}

.tag {
  padding: 2px 9px;
  font-size: 11.5px;
  color: var(--cn-ink-2);
  white-space: nowrap;
  background: var(--cn-surface-3);
  border-radius: var(--cn-r-pill);
}

.tag.is-blue {
  color: var(--cn-blue);
  background: var(--cn-blue-soft);
}

.tag.is-amber {
  color: color-mix(in srgb, var(--cn-amber) 72%, var(--cn-ink));
  background: color-mix(in srgb, var(--cn-amber) 14%, var(--cn-surface));
}

.tag.is-green {
  color: color-mix(in srgb, var(--cn-green) 72%, var(--cn-ink));
  background: color-mix(in srgb, var(--cn-green) 12%, var(--cn-surface));
}

.settings-state {
  display: flex;
  flex: 0 0 auto;
  align-items: center;
  justify-content: center;
  padding: 8px 0;
}

.ai-config-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
}

.ai-readonly {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
}

.config-list {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0 20px;
  margin: 0;
}

.config-row {
  display: grid;
  grid-template-columns: 88px minmax(0, 1fr);
  gap: 10px;
  align-items: baseline;
  min-width: 0;
  padding: 7px 0;
  font-size: 12.5px;
  border-top: 1px solid var(--cn-line);
}

.config-row dt {
  font-weight: 600;
  color: var(--cn-ink);
}

.config-row dd {
  min-width: 0;
  margin: 0;
  overflow: hidden;
  font-family: var(--cn-mono);
  font-size: 11.5px;
  color: var(--cn-ink-2);
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 表单：两项一行，字段自身不换行，其余控件整行铺开 */
.ai-form {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 12px;
  align-items: start;
  min-width: 0;
}

.ai-field {
  margin-bottom: 0;
}

.ai-field :deep(.el-form-item__label) {
  padding-bottom: 4px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--cn-ink-3);
}

.ai-span {
  grid-column: 1 / -1;
}

.provider-select {
  width: 100%;
}

.key-hint {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--cn-ink-3);
}

.ai-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}

.ai-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.ai-clear-key {
  margin-left: auto;
}

.test-result {
  font-size: 12.5px;
  line-height: 1.6;
}

.test-result.is-success {
  color: color-mix(in srgb, var(--cn-green) 72%, var(--cn-ink));
}

.test-result.is-error {
  color: color-mix(in srgb, var(--cn-red) 72%, var(--cn-ink));
}

.ai-config-hint {
  margin: 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--cn-ink-3);
}

.config-hint {
  display: flex;
  flex: 0 0 auto;
  gap: 8px;
  align-items: flex-start;
  padding: 8px 12px;
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--cn-ink-2);
  background: var(--cn-surface-2);
  border-radius: var(--cn-r-md);
}

.config-hint.is-info {
  background: var(--cn-blue-soft);
}

.config-hint.is-warn {
  background: color-mix(in srgb, var(--cn-amber) 14%, var(--cn-surface));
}

.hint-icon {
  flex: 0 0 auto;
  margin-top: 2px;
  color: var(--cn-blue);
}

.config-hint.is-warn .hint-icon {
  color: color-mix(in srgb, var(--cn-amber) 72%, var(--cn-ink));
}

.hint-text b {
  margin-right: 6px;
  font-weight: 600;
  color: var(--cn-ink);
}

@media (max-width: 640px) {
  .config-list,
  .ai-form {
    grid-template-columns: minmax(0, 1fr);
  }

  .ai-clear-key {
    margin-left: 0;
  }
}
</style>
