<template>
  <section class="workspace-panel">
    <PageHeader title="账号管理" breadcrumb="Admin / Users">
      <span class="status">{{ accounts.length }} 个账号</span>
    </PageHeader>

    <div class="table-toolbar">
      <div class="table-toolbar-group">
        <input v-model="newUsername" class="field" placeholder="新用户名" />
        <PasswordField v-model="newPassword" placeholder="临时密码（至少 8 位）" autocomplete="new-password" style="width: 240px" />
        <button class="btn btn-primary" type="button" @click="create">创建账号</button>
      </div>
      <input
        v-model="q"
        class="field"
        type="search"
        placeholder="搜索账号..."
        aria-label="搜索账号"
      />
    </div>

    <p v-if="error" class="form-error" role="alert">{{ error }}</p>

    <div class="table-frame">
      <table class="data-table">
        <thead>
          <tr>
            <th>用户名</th>
            <th style="width: 140px">角色</th>
            <th style="width: 110px">状态</th>
            <th style="width: 110px">首次改密</th>
            <th style="width: 260px; text-align: right">操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="account in pagedAccounts" :key="account.userAccount">
            <td class="strong mono">{{ account.userAccount }}</td>
            <td>
              <span class="status" :class="account.role === 'USER' ? '' : 'success'">{{ roleLabel(account.role) }}</span>
            </td>
            <td>
              <span class="status" :class="account.status === 'ENABLED' ? 'success' : 'danger'">
                {{ account.status === "ENABLED" ? "启用" : "禁用" }}
              </span>
            </td>
            <td>
              <span class="status" :class="account.mustChangePassword ? 'warn' : ''">
                {{ account.mustChangePassword ? "需要" : "否" }}
              </span>
            </td>
            <td class="actions">
              <button class="btn btn-ghost btn-sm" type="button" @click="openResetDialog(account.userAccount)">重置密码</button>
              <button
                v-if="isSuperAdmin && account.role !== 'SUPER_ADMIN'"
                class="btn btn-ghost btn-sm"
                type="button"
                @click="toggleRole(account)"
              >
                {{ account.role === "ADMIN" ? "取消管理员" : "授予管理员" }}
              </button>
              <button
                class="btn btn-ghost btn-sm"
                type="button"
                :disabled="account.role === 'SUPER_ADMIN'"
                @click="toggleStatus(account)"
              >
                {{ account.status === "ENABLED" ? "禁用" : "启用" }}
              </button>
            </td>
          </tr>
          <tr v-if="!pagedAccounts.length">
            <td colspan="5" class="empty">没有匹配的账号</td>
          </tr>
        </tbody>
      </table>

      <PaginationBar
        :total="filteredAccounts.length"
        :page="page"
        :page-size="pageSize"
        unit="个账号"
        @update:page="page = $event"
        @update:page-size="pageSize = $event"
      />
    </div>

    <ConfirmDialog
      :open="Boolean(resetTarget)"
      :title="`重置密码 · ${resetTarget ?? ''}`"
      mode="prompt"
      input-label="新的临时密码（至少 8 位）"
      input-placeholder="输入临时密码"
      confirm-text="重置"
      :busy="dialogBusy"
      :error="dialogError"
      @confirm="submitResetPassword"
      @cancel="resetTarget = null"
    />
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { api, ApiError } from "../api";
import PasswordField from "../components/PasswordField.vue";
import PageHeader from "../components/PageHeader.vue";
import PaginationBar from "../components/PaginationBar.vue";
import ConfirmDialog from "../components/ConfirmDialog.vue";
import { useToast } from "../composables/useToast";
import type { Account } from "../mock/model";

const toast = useToast();
const accounts = ref<Account[]>([]);
const newUsername = ref("");
const newPassword = ref("");
const q = ref("");
const page = ref(1);
const pageSize = ref(10);
const error = ref("");
const currentRole = ref("");
const resetTarget = ref<string | null>(null);
const dialogBusy = ref(false);
const dialogError = ref("");

const isSuperAdmin = computed(() => currentRole.value === "SUPER_ADMIN");

const filteredAccounts = computed(() => {
  const kw = q.value.trim().toLowerCase();
  return kw ? accounts.value.filter((a) => a.userAccount.toLowerCase().includes(kw)) : accounts.value;
});

const pagedAccounts = computed(() => {
  const start = (page.value - 1) * pageSize.value;
  return filteredAccounts.value.slice(start, start + pageSize.value);
});

watch(q, () => { page.value = 1; });

function roleLabel(role: string): string {
  switch (role) {
    case "SUPER_ADMIN": return "超级管理员";
    case "ADMIN": return "管理员";
    default: return "普通用户";
  }
}

async function load() {
  const [list, me] = await Promise.all([
    api<Account[]>("/users"),
    api<{ role: string }>("/me"),
  ]);
  accounts.value = list;
  currentRole.value = me.role;
}

async function create() {
  error.value = "";
  try {
    await api("/users", { method: "POST", body: { userAccount: newUsername.value, password: newPassword.value } });
    newUsername.value = "";
    newPassword.value = "";
    toast.success("账号已创建");
    await load();
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : "创建失败";
  }
}

function openResetDialog(userAccount: string) {
  dialogError.value = "";
  resetTarget.value = userAccount;
}

async function submitResetPassword(password: string) {
  if (!resetTarget.value) return;
  dialogBusy.value = true;
  dialogError.value = "";
  try {
    await api(`/users/${resetTarget.value}/password/reset`, { method: "POST", body: { password } });
    resetTarget.value = null;
    toast.success("密码已重置");
    await load();
  } catch (e) {
    dialogError.value = e instanceof ApiError ? e.message : "重置失败";
  } finally {
    dialogBusy.value = false;
  }
}

async function toggleRole(account: Account) {
  error.value = "";
  try {
    await api(`/users/${account.userAccount}/role`, {
      method: "POST",
      body: { role: account.role === "ADMIN" ? "USER" : "ADMIN" },
    });
    toast.success("角色已更新");
    await load();
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : "操作失败";
  }
}

async function toggleStatus(account: Account) {
  const action = account.status === "ENABLED" ? "disable" : "enable";
  await api(`/users/${account.userAccount}/${action}`, { method: "POST" });
  toast.success(action === "disable" ? "账号已禁用" : "账号已启用");
  await load();
}

onMounted(load);
</script>
