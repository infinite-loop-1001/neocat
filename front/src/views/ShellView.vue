<template>
  <div class="app-shell">
    <header class="masthead">
      <router-link class="brand" to="/services" aria-label="NeoCat">
        <span class="brand-mark" aria-hidden="true"><span /><span /><span /><span /></span>
        <span>NeoCat</span>
      </router-link>

      <nav class="product-nav" aria-label="系统导航">
        <router-link to="/services">服务报表</router-link>
        <router-link to="/dashboards">组织大盘</router-link>
        <router-link to="/alerts">告警</router-link>
      </nav>

      <div class="app-context">
        <span class="app-context-label">当前服务</span>
        <span class="context-service">{{ service || "未选择" }}</span>
        <span v-if="timezone" class="context-tz">TZ {{ timezone }}</span>
      </div>

      <div class="masthead-actions">
        <div v-if="isAdmin" class="admin-pop">
          <button class="icon-button" type="button" aria-label="管理" title="系统管理" @click="adminOpen = !adminOpen">
            <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.4" aria-hidden="true">
              <circle cx="8" cy="8" r="2.4" />
              <path d="M8 1.6v1.6M8 12.8v1.6M1.6 8h1.6M12.8 8h1.6M3.5 3.5l1.1 1.1M11.4 11.4l1.1 1.1M12.5 3.5l-1.1 1.1M4.6 11.4l-1.1 1.1" />
            </svg>
          </button>
          <div v-if="adminOpen" class="admin-menu" @click="adminOpen = false">
            <router-link to="/admin/users">账号管理</router-link>
            <router-link to="/admin/orgs">组织树</router-link>
            <router-link to="/admin/platform">平台配置</router-link>
          </div>
        </div>
        <span class="user-label">{{ me }}</span>
        <button class="icon-button" type="button" aria-label="退出" title="退出登录" @click="logout">
          <svg viewBox="0 0 16 16" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.4" aria-hidden="true">
            <path d="M6.5 2.5H3.5v11h3" />
            <path d="M10.5 5l3 3-3 3M13.5 8h-7" />
          </svg>
        </button>
      </div>
    </header>

    <div class="page">
      <aside class="side-rail" aria-label="监控域导航">
        <p class="side-title">MONITOR DOMAIN</p>
        <div class="rail-list">
          <router-link
            v-for="domain in domains"
            :key="domain.kind"
            class="rail-link"
            :class="{ 'is-active': kind === domain.kind }"
            :to="domainPath(domain.kind)"
          >
            <span class="rail-link-label">
              <svg v-if="domain.kind === 'TRANSACTION'" class="rail-icon" viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.4" aria-hidden="true">
                <path d="M2.5 5.5h11M10.5 2.5l3 3-3 3M13.5 10.5h-11M5.5 7.5l-3 3 3 3" />
              </svg>
              <svg v-else-if="domain.kind === 'EVENT'" class="rail-icon" viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.4" aria-hidden="true">
                <path d="M9 1.8L3.5 9h4.3L7 14.2 12.5 7H8.2L9 1.8z" />
              </svg>
              <svg v-else-if="domain.kind === 'PROBLEM'" class="rail-icon" viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.4" aria-hidden="true">
                <path d="M8 2.2L14 13H2L8 2.2zM8 6.2v3.3M8 11.2v.6" />
              </svg>
              <svg v-else-if="domain.kind === 'HEARTBEAT'" class="rail-icon" viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.4" aria-hidden="true">
                <path d="M1.5 8.5h3l1.6-4.2 2.4 7.4 1.8-4.5 1.2 1.3h3" />
              </svg>
              <svg v-else-if="domain.kind === 'METRIC'" class="rail-icon" viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.4" aria-hidden="true">
                <path d="M2.5 13.5V2.5M2.5 13.5h11M5.5 10.5V7.5M8.5 10.5V4.5M11.5 10.5V6.5" />
              </svg>
              <svg v-else class="rail-icon" viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.4" aria-hidden="true">
                <rect x="2" y="2.5" width="4" height="4" />
                <rect x="10" y="2.5" width="4" height="4" />
                <rect x="6" y="9.5" width="4" height="4" />
                <path d="M6 4.5h4M4 6.5v1.5h4v1.5M12 6.5v1.5H8" />
              </svg>
              <span>{{ domain.label }}</span>
            </span>
          </router-link>
        </div>

        <hr class="side-divider" />

        <div class="side-section-head">
          <p class="side-title">SERVICES</p>
          <span class="side-count">{{ services.length }}</span>
        </div>
        <div class="rail-search">
          <input v-model="q" class="field app-search" placeholder="搜索服务" aria-label="搜索服务" />
        </div>
        <div class="rail-apps">
          <router-link
            v-for="s in filteredServices"
            :key="s.name"
            class="rail-link"
            :class="{ 'is-active': s.name === service }"
            :to="`/svc/${s.name}/${kind.toLowerCase()}`"
          >
            <span class="rail-link-label mono">{{ s.name }}</span>
            <span class="rail-count">{{ s.instances.length }}</span>
          </router-link>
        </div>
      </aside>

      <main class="workspace">
        <router-view />
      </main>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { api } from "../api";

interface ServiceRow {
  name: string;
  instances: string[];
}

const route = useRoute();
const router = useRouter();
const me = ref("");
const role = ref("");
const q = ref("");
const adminOpen = ref(false);
const services = ref<ServiceRow[]>([]);
const timezone = ref("");

/** PRD 支持的服务报表域（不含已排除的应用总览、Business、Hosts）。 */
const domains = [
  { kind: "TRANSACTION", label: "Transaction" },
  { kind: "EVENT", label: "Event" },
  { kind: "PROBLEM", label: "Problem" },
  { kind: "HEARTBEAT", label: "Heartbeat" },
  { kind: "METRIC", label: "Metric" },
  { kind: "DEPENDENCY", label: "Dependency" },
];

const service = computed(() => (route.params.service as string) ?? "");
const kind = computed(() => {
  const segments = route.path.split("/");
  const found = domains.find((d) => d.kind.toLowerCase() === segments[3]);
  return found?.kind ?? "TRANSACTION";
});

const isAdmin = computed(() => role.value === "ADMIN" || role.value === "SUPER_ADMIN");

const filteredServices = computed(() => {
  const keyword = q.value.trim().toLowerCase();
  return keyword ? services.value.filter((s) => s.name.toLowerCase().includes(keyword)) : services.value;
});

function domainPath(domainKind: string): string {
  const target = service.value || services.value[0]?.name;
  if (!target) return "/services";
  return `/svc/${target}/${domainKind.toLowerCase()}`;
}

async function load() {
  try {
    const account = await api<{ userAccount: string; role: string }>("/me");
    me.value = account.userAccount;
    role.value = account.role;
  } catch {
    // 会话失效时记住当前页，登录后回到原处而不是落回首页
    await router.push({ path: "/login", query: { redirect: route.fullPath } });
    return;
  }
  services.value = await api<ServiceRow[]>("/services");
  const profile = await api<{ timezone: string }>("/platform");
  timezone.value = profile.timezone;
}

async function logout() {
  try {
    await api("/logout", { method: "POST" });
  } finally {
    await router.push("/login");
  }
}

onMounted(load);
watch(() => route.path, load);
</script>
