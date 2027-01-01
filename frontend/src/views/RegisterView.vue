<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import AuthCard from '@/components/AuthCard.vue'
import CaptchaField from '@/components/CaptchaField.vue'
import { useAuthStore } from '@/stores/auth'
import { toErrorMessage } from '@/utils/errors'
import { usernamePolicyError } from '@/utils/usernamePolicy'
import { utf8ByteLength } from '@/utils/utf8'

interface RegisterForm {
  username: string
  password: string
  confirmPassword: string
  captchaId: string
  captchaCode: string
}

const auth = useAuthStore()
const router = useRouter()

const formRef = ref<FormInstance>()
const captchaFieldRef = ref<InstanceType<typeof CaptchaField>>()
const submitting = ref(false)
const form = reactive<RegisterForm>({
  username: '',
  password: '',
  confirmPassword: '',
  captchaId: '',
  captchaCode: '',
})

const rules: FormRules<RegisterForm> = {
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    {
      validator: (_rule, value: string, callback) => {
        const error = usernamePolicyError(value)
        if (error) callback(new Error(error))
        else callback()
      },
      trigger: 'blur',
    },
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
  confirmPassword: [
    { required: true, message: '请再次输入密码', trigger: 'blur' },
    {
      validator: (_rule, value: string, callback) => {
        if (value !== form.password) {
          callback(new Error('两次输入的密码不一致'))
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
  const usernameError = usernamePolicyError(form.username)
  if (usernameError) return usernameError
  if (form.password.length < 8 || form.password.length > 64) return '密码长度需为 8-64 个字符'
  if (utf8ByteLength(form.password) > 72) return '密码过长（UTF-8 编码不能超过 72 字节）'
  if (form.confirmPassword !== form.password) return '两次输入的密码不一致'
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
    await auth.register(form.username.trim(), form.password, form.captchaId, form.captchaCode)
    ElMessage.success('注册成功，请登录')
    await router.push({ name: 'login' })
  } catch (error) {
    ElMessage.error(toErrorMessage(error, '注册失败'))
    // 验证码是一次性的：注册失败（无论验证码错还是用户名冲突）后当前 captchaId 已作废，必须换新图
    await captchaFieldRef.value?.refresh()
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <AuthCard title="注册" subtitle="创建账号，开始记录你的课程笔记">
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
          size="large"
          placeholder="请输入用户名"
          autocomplete="username"
        />
        <!-- 规则来自 utils/usernamePolicy.ts 的 USERNAME_PATTERN：3-50 位，仅限字母、数字、下划线 -->
        <p class="auth-hint">3-50 位，仅限字母、数字或下划线</p>
      </el-form-item>
      <el-form-item label="密码" prop="password">
        <el-input
          v-model="form.password"
          type="password"
          size="large"
          show-password
          placeholder="请输入密码"
          autocomplete="new-password"
        />
        <!-- 规则来自本文件的 rules.password：8-64 个字符，且 UTF-8 编码后不超过 72 字节 -->
        <p class="auth-hint">8-64 个字符，UTF-8 编码后不超过 72 字节</p>
      </el-form-item>
      <el-form-item label="确认密码" prop="confirmPassword">
        <el-input
          v-model="form.confirmPassword"
          type="password"
          size="large"
          show-password
          placeholder="请再次输入密码"
          autocomplete="new-password"
        />
      </el-form-item>
      <el-form-item label="验证码" prop="captchaCode">
        <CaptchaField
          ref="captchaFieldRef"
          v-model="form.captchaCode"
          v-model:captcha-id="form.captchaId"
        />
        <!-- 刷新能力来自 CaptchaField：图片包在原生按钮里，鼠标点击或键盘 Enter/Space 都可刷新 -->
        <p class="auth-hint">点击图片或按回车可刷新</p>
      </el-form-item>
      <el-form-item class="auth-submit-item">
        <el-button
          type="primary"
          size="large"
          native-type="submit"
          :loading="submitting"
          class="auth-submit"
        >
          注册
        </el-button>
      </el-form-item>
    </el-form>
    <template #footer>
      <span>已有账号？</span>
      <RouterLink to="/login">去登录</RouterLink>
    </template>
  </AuthCard>
</template>
