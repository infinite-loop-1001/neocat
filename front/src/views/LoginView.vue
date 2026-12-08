<template>
  <div class="login-page">
    <form class="login-panel" @submit.prevent="submit">
      <header class="login-head">
        <div class="login-brand-row">
          <span class="brand-mark" aria-hidden="true"><span /><span /><span /><span /></span>
          <h1>NeoCat</h1>
        </div>
        <p class="login-sub">应用监控平台</p>
      </header>

      <p v-if="setupMessage" class="form-success" role="status">{{ setupMessage }}</p>

      <div class="login-field">
        <label class="field-label" for="username">用户名</label>
        <input id="username" v-model="username" class="field" autocomplete="username" required />
      </div>

      <div class="login-field">
        <label class="field-label" for="password">密码</label>
        <PasswordField id="password" v-model="password" autocomplete="current-password" required />
      </div>

      <p v-if="error" class="form-error" role="alert">{{ error }}</p>

      <button class="btn btn-primary login-submit" type="submit" :disabled="busy">
        {{ busy ? "登录中…" : "登录" }}
      </button>
    </form>
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { api, ApiError } from "../api";
import { safeRedirect } from "../navigation-target";
import PasswordField from "../components/PasswordField.vue";

const router = useRouter();
const route = useRoute();
const setupMessage = computed(() => route.query.setup === "complete"
  ? "平台初始化成功，请使用刚创建的超级管理员账号登录。"
  : route.query.setup === "already" ? "平台已初始化，请使用已有账号登录；本次未创建新账号。" : "");
const username = ref("");
const password = ref("");
const error = ref("");
const busy = ref(false);
// 守卫把原页面带进 query；登录后优先回到它。
const redirectTo = computed(() => safeRedirect(route.query.redirect));

async function submit() {
  error.value = "";
  busy.value = true;
  try {
    const result = await api<{
      mustChangePassword: boolean;
      entry: { type: string; service?: string; kind?: string };
    }>("/login", { method: "POST", body: { userAccount: username.value, password: password.value } });

    // 首次登录 / 重置后必须先改密（PRD 01 §4.3）
    if (result.mustChangePassword) {
      await router.push(
        redirectTo.value
          ? { path: "/change-password", query: { redirect: redirectTo.value } }
          : "/change-password",
      );
      return;
    }
    // 刷新/直达链接回到原页面；否则按 PRD 01 §4.1 进入最近访问服务或服务列表
    if (redirectTo.value) {
      await router.push(redirectTo.value);
    } else if (result.entry.type === "SERVICE_TRANSACTION" && result.entry.service) {
      await router.push(`/svc/${result.entry.service}/transaction`);
    } else {
      await router.push("/services");
    }
  } catch (e) {
    // 统一凭据错误：不区分账号是否存在（PRD 01 §4.1）
    error.value = e instanceof ApiError ? e.message : "登录失败";
  } finally {
    busy.value = false;
  }
}
</script>
