<script setup lang="ts">
// 文件作用：登录/注册共用的图像验证码输入组件，负责获取验证码图片、点击刷新并暴露当前 captchaId。
// 所属层次：组件层（可复用表单组件）
// 代码逻辑：
// 1. 组件挂载时自动请求一张验证码；图片以 data URI 直接渲染，点击图片触发 refresh() 换新图。
// 2. 通过双 v-model 与父表单通信：modelValue 是用户输入的验证码字符，captchaId 是当前图片对应的标识，
//    每次换图都会 emit 新的 captchaId 并清空已输入的字符。
// 3. defineExpose 暴露 refresh()：因为验证码是一次性的（提交失败即作废），父组件在登录/注册失败后
//    必须调用 refresh() 换新图，否则用户会拿着已作废的 captchaId 重试。
import { onMounted, ref } from 'vue'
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

async function refresh() {
  const challenge = await getCaptcha()
  imageUrl.value = challenge.image
  emit('update:captchaId', challenge.captchaId)
  emit('update:modelValue', '')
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
    <img
      v-if="imageUrl"
      class="captcha-image"
      :src="imageUrl"
      alt="验证码图片"
      title="点击刷新验证码"
      @click="refresh"
    />
    <span v-else class="captcha-placeholder">加载中…</span>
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

.captcha-image {
  /* 与 large 输入框等高（含边框）：--el-component-size-large 来自 Element Plus 基础样式 */
  box-sizing: border-box;
  height: var(--el-component-size-large);
  border-radius: var(--cn-r-sm);
  border: 1px solid var(--cn-line);
  cursor: pointer;
}

.captcha-placeholder {
  font-size: 12px;
  color: var(--cn-ink-2);
}
</style>
