<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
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
  <el-card class="settings-card ai-config-card" shadow="never">
    <template #header>
      <div class="card-header">
        <h2 class="card-title">AI 配置</h2>
        <el-tag
          v-if="settings"
          size="small"
          :type="settings.runtimeOverride ? 'warning' : 'info'"
          effect="plain"
        >
          {{ settings.runtimeOverride ? '在线覆盖生效' : '使用环境变量' }}
        </el-tag>
      </div>
    </template>

    <div v-if="error && !settings" class="settings-state">
      <el-empty :description="`AI 配置加载失败：${error}`">
        <el-button type="primary" @click="loadSettings">重试</el-button>
      </el-empty>
    </div>
    <div v-else v-loading="loading" class="ai-config-body">
      <template v-if="settings">
        <div v-if="!settings.canEdit" class="ai-readonly">
          <el-descriptions :column="2" border>
            <el-descriptions-item label="提供方">{{ settings.provider }}</el-descriptions-item>
            <el-descriptions-item label="服务地址">
              {{ settings.baseUrl || (settings.configured ? '已配置（地址仅管理员可见）' : '—') }}
            </el-descriptions-item>
            <el-descriptions-item label="模型">{{ settings.model }}</el-descriptions-item>
            <el-descriptions-item label="配置状态">
              <el-tag
                size="small"
                :type="settings.configured ? 'success' : 'warning'"
                effect="plain"
              >
                {{ settings.configured ? '已配置' : '未配置' }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="API Key 来源">
              {{ sourceLabel(settings.apiKeySource) }}
            </el-descriptions-item>
            <el-descriptions-item label="API Key">
              {{ settings.configured ? settings.apiKeyMasked : '—' }}
            </el-descriptions-item>
          </el-descriptions>
          <el-alert
            class="config-hint"
            type="info"
            :closable="false"
            show-icon
            title="AI 配置由管理员统一管理"
            description="当前账号可以查看生效配置，但不能在线修改。请管理员在设置页修改，或由运维通过环境变量配置。"
          />
        </div>

        <el-form v-else class="ai-form" label-position="top" @submit.prevent="handleSave">
          <el-form-item label="提供方">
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
          <el-form-item label="服务地址 (baseUrl)">
            <el-input
              v-model.trim="form.baseUrl"
              data-testid="ai-base-url"
              placeholder="https://api.deepseek.com"
              autocomplete="off"
            />
          </el-form-item>
          <el-form-item label="模型 (model)">
            <el-input
              v-model.trim="form.model"
              data-testid="ai-model"
              placeholder="deepseek-chat"
              autocomplete="off"
            />
          </el-form-item>
          <el-form-item label="API Key">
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
            <div class="key-hint">
              Key 仅以 AES-GCM
              密文保存在服务端，页面不会回显完整值；修改服务地址的协议、主机或端口时需重新填写 API
              Key 或勾选清除在线 Key。
            </div>
          </el-form-item>
          <el-checkbox v-if="settings.apiKeySource === 'runtime'" v-model="form.clearApiKey">
            清除在线保存的 API Key（回退环境变量）
          </el-checkbox>

          <div class="ai-actions">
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
          </div>
          <div v-if="testResult" class="test-result" :class="`is-${testResult.type}`" role="status">
            {{ testResult.message }}
          </div>
          <p class="ai-config-hint">
            保存后立即生效，无需重启；在线配置仅支持公网 HTTPS
            地址，优先于环境变量。恢复环境变量会删除在线覆盖（包括在线 API Key）。
          </p>
        </el-form>

        <el-alert
          v-if="settings && !settings.configured"
          class="config-hint"
          type="warning"
          :closable="false"
          show-icon
          title="AI 服务尚未配置"
          :description="
            settings?.canEdit
              ? '请在下方填写并保存 API Key，或在服务端环境变量中配置 AI_API_KEY / DEEPSEEK_API_KEY / GLM_API_KEY。'
              : '请管理员在设置页填写并保存 API Key，或在服务端环境变量中配置 AI_API_KEY / DEEPSEEK_API_KEY / GLM_API_KEY。'
          "
        />
      </template>
    </div>
  </el-card>
</template>

<style scoped>
.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.card-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
}

.settings-state {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 180px;
}

.ai-config-body {
  min-height: 80px;
}

.ai-form {
  max-width: 640px;
}

.provider-select {
  width: 100%;
}

.key-hint {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--el-text-color-secondary);
}

.ai-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 16px;
}

.ai-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.test-result {
  margin-top: 12px;
  font-size: 13px;
  line-height: 1.6;
}

.test-result.is-success {
  color: var(--el-color-success);
}

.test-result.is-error {
  color: var(--el-color-danger);
}

.ai-config-hint {
  margin: 12px 0 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--el-text-color-secondary);
}

.config-hint {
  margin-top: 12px;
}
</style>
