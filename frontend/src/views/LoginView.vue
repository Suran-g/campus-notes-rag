<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import CaptchaField from '@/components/CaptchaField.vue'
import { useAuthStore } from '@/stores/auth'
import { toErrorMessage } from '@/utils/errors'
import { utf8ByteLength } from '@/utils/utf8'

interface LoginForm {
  username: string
  password: string
  captchaId: string
  captchaCode: string
}

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()

const formRef = ref<FormInstance>()
const captchaFieldRef = ref<InstanceType<typeof CaptchaField>>()
const submitting = ref(false)
const form = reactive<LoginForm>({ username: '', password: '', captchaId: '', captchaCode: '' })

const rules: FormRules<LoginForm> = {
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    { min: 3, max: 50, message: '用户名长度需为 3-50 个字符', trigger: 'blur' },
  ],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 8, max: 64, message: '密码长度需为 8-64 个字符', trigger: 'blur' },
    {
      validator: (_rule, value: string, callback) => {
        if (value && utf8ByteLength(value) > 72) {
          callback(new Error('密码过长（UTF-8 编码不能超过 72 字节）'))
        } else {
          callback()
        }
      },
      trigger: 'blur',
    },
  ],
  captchaCode: [{ required: true, message: '请输入验证码', trigger: 'blur' }],
}

// Keep submit gated even if el-form validation is unavailable at runtime.
function firstValidationError(): string | null {
  const username = form.username.trim()
  if (username.length < 3 || username.length > 50) return '用户名长度需为 3-50 个字符'
  if (form.password.length < 8 || form.password.length > 64) return '密码长度需为 8-64 个字符'
  if (utf8ByteLength(form.password) > 72) return '密码过长（UTF-8 编码不能超过 72 字节）'
  if (!form.captchaCode) return '请输入验证码'
  return null
}

async function handleSubmit() {
  if (!formRef.value) return
  const formValid = await formRef.value.validate().catch(() => false)
  const validationError = firstValidationError()
  if (!formValid || validationError) {
    if (validationError) ElMessage.error(validationError)
    return
  }

  submitting.value = true
  try {
    await auth.login(form.username.trim(), form.password, form.captchaId, form.captchaCode)
    const redirect = route.query.redirect
    await router.push(typeof redirect === 'string' ? redirect : '/')
  } catch (error) {
    ElMessage.error(toErrorMessage(error, '登录失败'))
    // 验证码是一次性的：登录失败（无论验证码错还是密码错）后当前 captchaId 已作废，必须换新图
    await captchaFieldRef.value?.refresh()
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="auth-page">
    <el-card class="auth-card">
      <template #header>
        <h1 class="auth-title">登录</h1>
      </template>
      <el-form
        ref="formRef"
        :model="form"
        :rules="rules"
        label-position="top"
        @submit.prevent="handleSubmit"
      >
        <el-form-item label="用户名" prop="username">
          <el-input
            v-model.trim="form.username"
            placeholder="请输入用户名"
            autocomplete="username"
          />
        </el-form-item>
        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            placeholder="请输入密码"
            autocomplete="current-password"
          />
        </el-form-item>
        <el-form-item label="验证码" prop="captchaCode">
          <CaptchaField
            ref="captchaFieldRef"
            v-model="form.captchaCode"
            v-model:captcha-id="form.captchaId"
          />
        </el-form-item>
        <el-form-item>
          <el-button
            type="primary"
            native-type="submit"
            :loading="submitting"
            class="auth-submit"
          >
            登录
          </el-button>
        </el-form-item>
      </el-form>
      <div class="auth-footer">
        <span>还没有账号？</span>
        <RouterLink to="/register">去注册</RouterLink>
        <span class="footer-sep">·</span>
        <RouterLink to="/about">关于</RouterLink>
      </div>
    </el-card>
  </div>
</template>

<style scoped>
.auth-page {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100vh;
  background: var(--cn-canvas);
}

.auth-card {
  width: 360px;
  max-width: 92vw;
}

.auth-title {
  margin: 0;
  font-size: 20px;
}

.auth-submit {
  width: 100%;
}

.auth-footer {
  display: flex;
  justify-content: center;
  gap: 4px;
  font-size: 14px;
  color: var(--cn-ink-2);
}

.footer-sep {
  color: var(--cn-ink-3);
}
</style>
