<script setup lang="ts">
// 文件作用：登录/注册共用的图像验证码输入组件，负责获取验证码图片、点击刷新并暴露当前 captchaId。
// 所属层次：组件层（可复用表单组件）
// 代码逻辑：
// 1. 组件挂载时自动请求一张验证码；图片以 data URI 直接渲染。刷新入口是包住图片的原生
//    <button>，鼠标点击、键盘 Enter/Space 与读屏器激活都会触发 refresh() 换新图。
// 2. 通过双 v-model 与父表单通信：modelValue 是用户输入的验证码字符，captchaId 是当前图片对应的标识，
//    每次换图都会 emit 新的 captchaId 并清空已输入的字符。
// 3. defineExpose 暴露 refresh()：因为验证码是一次性的（提交失败即作废），父组件在登录/注册失败后
//    必须调用 refresh() 换新图，否则用户会拿着已作废的 captchaId 重试。
// 4. 非首次刷新成功后，通过 role=status 的 aria-live 区域播报“验证码已刷新”；首次挂载只加载不播报，
//    避免进入页面就打断读屏。刷新失败时保留旧图并播报失败，按钮可再次触发重试。
import { nextTick, onMounted, ref } from 'vue'
import { getCaptcha } from '@/api/captcha'

const props = defineProps<{
  modelValue: string
  captchaId: string
}>()

const emit = defineEmits<{
  'update:modelValue': [value: string]
  'update:captchaId': [value: string]
}>()

const imageUrl = ref('')
const announcement = ref('')
const refreshing = ref(false)
const loadFailed = ref(false)
// 首次挂载的加载不是“刷新”，不播报；之后的刷新（含首次失败后的重试）才播报。
let firstLoad = true

async function refresh() {
  // 请求进行中忽略重复触发（连点/长按 Enter），避免同时发出多个验证码请求。
  if (refreshing.value) return
  const isInitialLoad = firstLoad
  firstLoad = false
  refreshing.value = true
  try {
    const challenge = await getCaptcha()
    imageUrl.value = challenge.image
    loadFailed.value = false
    emit('update:captchaId', challenge.captchaId)
    emit('update:modelValue', '')
    if (!isInitialLoad) {
      await announce('验证码已刷新')
    }
  } catch {
    // 保留当前仍可辨认的旧图；没有图时把占位文案换成失败提示，允许按按钮重试。
    loadFailed.value = !imageUrl.value
    await announce(imageUrl.value ? '验证码刷新失败，请重试' : '验证码加载失败，请重试')
  } finally {
    refreshing.value = false
  }
}

/** 先清空再写入：同一句文案重复刷新时也能让 aria-live 区域重新播报。 */
async function announce(message: string) {
  announcement.value = ''
  await nextTick()
  announcement.value = message
}

function handleRefreshKeydown(event: KeyboardEvent) {
  // 长按产生的重复 keydown 不重复换图；输入法组合期间的 Enter 留给 IME。
  if (event.repeat || event.isComposing) return
  void refresh()
}

onMounted(refresh)

defineExpose({ refresh })
</script>

<template>
  <div class="captcha-field">
    <el-input
      :model-value="modelValue"
      size="large"
      placeholder="请输入验证码"
      maxlength="8"
      autocomplete="off"
      class="captcha-input"
      @update:model-value="emit('update:modelValue', $event)"
    />
    <!--
      原生 button：可 Tab 聚焦、Enter/Space 激活、读屏器报告“按钮 + 刷新验证码”，
      并自带清晰的焦点环；按钮内保留图片与占位文案的原有布局。
    -->
    <button
      type="button"
      class="captcha-refresh"
      aria-label="刷新验证码"
      title="点击或按回车刷新验证码"
      :aria-busy="refreshing"
      @click="refresh"
      @keydown.enter.prevent="handleRefreshKeydown"
      @keydown.space.prevent="handleRefreshKeydown"
    >
      <img
        v-if="imageUrl"
        class="captcha-image"
        :src="imageUrl"
        alt="验证码图片，点击或按回车刷新"
      />
      <span v-else class="captcha-placeholder">
        {{ loadFailed ? '加载失败，点击重试' : '加载中…' }}
      </span>
    </button>
    <span class="captcha-status" role="status" aria-live="polite">{{ announcement }}</span>
  </div>
</template>

<style scoped>
.captcha-field {
  display: flex;
  gap: 8px;
  align-items: center;
  width: 100%;
}

.captcha-input {
  flex: 1;
}

.captcha-refresh {
  display: inline-flex;
  flex: 0 0 auto;
  align-items: center;
  justify-content: center;
  padding: 0;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: var(--cn-r-sm);
}

.captcha-refresh:focus-visible {
  outline: 2px solid var(--cn-blue);
  outline-offset: 2px;
}

.captcha-image {
  /* 与 large 输入框等高（含边框）：--el-component-size-large 来自 Element Plus 基础样式 */
  box-sizing: border-box;
  display: block;
  height: var(--el-component-size-large);
  border-radius: var(--cn-r-sm);
  border: 1px solid var(--cn-line);
}

.captcha-placeholder {
  font-size: 12px;
  color: var(--cn-ink-2);
}

/* 视觉隐藏但保留给读屏器的播报区域。 */
.captcha-status {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}
</style>
