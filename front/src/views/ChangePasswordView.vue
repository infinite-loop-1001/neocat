<template>
  <div class="login-page">
    <form class="login-panel" @submit.prevent="submit">
      <header class="login-head">
        <div class="login-brand-row">
          <span class="brand-mark" aria-hidden="true"><span /><span /><span /><span /></span>
          <h1>修改密码</h1>
        </div>
        <p class="login-sub">首次登录或密码重置后必须先修改密码</p>
      </header>

      <div class="login-field">
        <label class="field-label" for="old">当前密码</label>
        <PasswordField id="old" v-model="oldPassword" autocomplete="current-password" required />
      </div>

      <div class="login-field">
        <label class="field-label" for="next">新密码（至少 8 位）</label>
        <PasswordField id="next" v-model="newPassword" autocomplete="new-password" required />
      </div>

      <div class="login-field">
        <label class="field-label" for="confirm">确认新密码</label>
        <PasswordField id="confirm" v-model="confirmPassword" autocomplete="new-password" required />
      </div>

      <p v-if="error" class="form-error" role="alert">{{ error }}</p>

      <button class="btn btn-primary login-submit" type="submit" :disabled="busy">
        {{ busy ? "提交中…" : "提交" }}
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
const oldPassword = ref("");
const newPassword = ref("");
const confirmPassword = ref("");
const error = ref("");
const busy = ref(false);
const redirectTo = computed(() => safeRedirect(route.query.redirect));

async function submit() {
  error.value = "";
  if (newPassword.value !== confirmPassword.value) {
    error.value = "两次输入的新密码不一致";
    return;
  }
  busy.value = true;
  try {
    await api("/me/password", {
      method: "POST",
      body: { oldPassword: oldPassword.value, newPassword: newPassword.value },
    });
    await router.push(redirectTo.value ?? "/services");
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : "修改失败";
  } finally {
    busy.value = false;
  }
}
</script>
