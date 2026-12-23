<template>
  <div class="app-shell">
    <header class="masthead">
      <router-link class="brand" to="/services" aria-label="NeoCat">
        <span class="brand-mark" aria-hidden="true"><span /><span /><span /><span /></span>
        <span>NeoCat</span>
      </router-link>

      <div ref="servicePickerRef" class="service-picker">
        <button
          class="service-picker-trigger"
          :class="{ 'is-open': serviceMenuOpen }"
          type="button"
          aria-haspopup="listbox"
          :aria-expanded="serviceMenuOpen"
          aria-label="选择服务"
          @click="toggleServiceMenu"
        >
          <span class="service-picker-label">服务</span>
          <span class="service-picker-value mono">{{ service || "选择服务" }}</span>
          <span v-if="activeService" class="service-picker-count mono">{{ activeService.instances.length }}</span>
          <span class="service-picker-kbd" aria-hidden="true">⌘K</span>
          <svg
            class="service-picker-chevron"
            viewBox="0 0 16 16"
            width="12"
            height="12"
            fill="none"
            stroke="currentColor"
            stroke-width="1.5"
            aria-hidden="true"
          >
            <path d="M4 6l4 4 4-4" />
          </svg>
        </button>

        <div v-if="serviceMenuOpen" class="service-picker-menu">
          <div class="service-picker-search">
            <svg
              class="service-picker-search-icon"
              viewBox="0 0 16 16"
              width="13"
              height="13"
              fill="none"
              stroke="currentColor"
              stroke-width="1.5"
              aria-hidden="true"
            >
              <circle cx="7" cy="7" r="4.5" />
              <path d="M10.5 10.5L14 14" />
            </svg>
            <input
              ref="serviceSearchInput"
              v-model="q"
              class="field service-picker-input"
              placeholder="模糊检索服务（如 ord / gw / py）"
              aria-label="模糊检索服务"
              @keydown="onServiceSearchKeydown"
            />
            <button
              v-if="q"
              class="service-picker-clear"
              type="button"
              aria-label="清空检索词"
              @click="q = ''"
            >
              ×
            </button>
          </div>

          <div class="service-picker-list" role="listbox" aria-label="服务列表">
            <button
              v-for="(s, idx) in filteredServices"
              :key="s.name"
              type="button"
              role="option"
              class="service-picker-option"
              :class="{ 'is-active': s.name === service, 'is-highlighted': idx === highlightedIndex }"
              :aria-selected="s.name === service"
              @click="selectService(s.name)"
              @mouseenter="highlightedIndex = idx"
            >
              <span class="service-picker-option-name mono">{{ s.name }}</span>
              <span class="service-picker-option-meta mono">{{ s.instances.length }} 实例</span>
            </button>
            <p v-if="!filteredServices.length" class="service-picker-empty">
              未找到匹配「{{ q }}」的服务
            </p>
          </div>

          <div class="service-picker-foot">
            <router-link class="service-picker-all" to="/services" @click="closeServiceMenu">
              查看全部服务（{{ services.length }}）→
            </router-link>
          </div>
        </div>
      </div>

      <div class="masthead-spacer" />

      <div class="masthead-actions">
        <span v-if="timezone" class="context-tz">TZ {{ timezone }}</span>
        <div v-if="isAdmin" ref="adminPopRef" class="admin-pop">
          <button class="admin-trigger" type="button" aria-label="管理" title="系统管理" @click="adminOpen = !adminOpen">
            <svg viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.4" aria-hidden="true">
              <circle cx="8" cy="8" r="2.4" />
              <path d="M8 1.6v1.6M8 12.8v1.6M1.6 8h1.6M12.8 8h1.6M3.5 3.5l1.1 1.1M11.4 11.4l1.1 1.1M12.5 3.5l-1.1 1.1M4.6 11.4l-1.1 1.1" />
            </svg>
            <span>Admin</span>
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
      <aside class="side-rail" aria-label="系统与监控域导航">
        <div class="side-title-row">
          <p class="side-title">MONITOR DOMAIN</p>
          <span v-if="service" class="side-service-badge">{{ service }}</span>
        </div>
        <div class="rail-list">
          <router-link
            v-for="domain in domains"
            :key="domain.kind"
            class="rail-link"
            :class="{ 'is-active': isServiceRoute && kind === domain.kind }"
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

        <p class="side-title">GLOBAL</p>
        <nav class="rail-list" aria-label="全局导航">
          <router-link
            v-for="item in globalNavItems"
            :key="item.key"
            class="rail-link"
            :class="{ 'is-active': isGlobalActive(item.to) }"
            :to="item.to"
          >
            <span class="rail-link-label">
              <svg v-if="item.key === 'TRACE'" class="rail-icon" viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.4" aria-hidden="true">
                <circle cx="3.5" cy="4" r="1.5" />
                <circle cx="12.5" cy="4" r="1.5" />
                <circle cx="12.5" cy="12" r="1.5" />
                <path d="M5 4h6M3.5 5.5v4.5a2 2 0 0 0 2 2H11" />
              </svg>
              <svg v-else-if="item.key === 'DASHBOARDS'" class="rail-icon" viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.4" aria-hidden="true">
                <rect x="2" y="2" width="5" height="5" />
                <rect x="9" y="2" width="5" height="5" />
                <rect x="2" y="9" width="5" height="5" />
                <rect x="9" y="9" width="5" height="5" />
              </svg>
              <svg v-else class="rail-icon" viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.4" aria-hidden="true">
                <path d="M8 2a4 4 0 0 0-4 4v2.8L2.5 11h11L12 8.8V6a4 4 0 0 0-4-4z" />
                <path d="M6.5 12.8a1.6 1.6 0 0 0 3 0" />
              </svg>
              <span>{{ item.label }}</span>
            </span>
          </router-link>
        </nav>
      </aside>

      <main class="workspace">
        <router-view />
      </main>
    </div>
    <ToastHost />
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { api } from "../api";
import { filterServicesFuzzy } from "../domain/service-search";
import ToastHost from "../components/ToastHost.vue";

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
const serviceMenuOpen = ref(false);
const highlightedIndex = ref(0);
const services = ref<ServiceRow[]>([]);
const timezone = ref("");
const servicePickerRef = ref<HTMLElement | null>(null);
const adminPopRef = ref<HTMLElement | null>(null);
const serviceSearchInput = ref<HTMLInputElement | null>(null);

/** 服务报表域。JVM 实例页对外叫 Host，路径是 host；报表类型仍是 HEARTBEAT。 */
const domains = [
  { kind: "TRANSACTION", label: "Transaction", slug: "transaction" },
  { kind: "EVENT", label: "Event", slug: "event" },
  { kind: "PROBLEM", label: "Problem", slug: "problem" },
  { kind: "HEARTBEAT", label: "Host", slug: "host" },
  { kind: "METRIC", label: "Metric", slug: "metric" },
  { kind: "DEPENDENCY", label: "Dependency", slug: "dependency" },
];

/** 跨服务与全局入口，统一置于侧边栏。 */
const globalNavItems = [
  { key: "TRACE", label: "Trace 查询", to: "/trace" },
  { key: "DASHBOARDS", label: "组织大盘", to: "/dashboards" },
  { key: "ALERTS", label: "告警", to: "/alerts" },
];

const service = computed(() => (route.params.service as string) ?? "");
const isServiceRoute = computed(() => route.path.startsWith("/svc/"));
const kind = computed(() => {
  const segments = route.path.split("/");
  const found = domains.find((d) => d.slug === segments[3]);
  return found?.kind ?? "TRANSACTION";
});

const activeService = computed(() =>
  services.value.find((item) => item.name === service.value) ?? null,
);

const isAdmin = computed(() => role.value === "ADMIN" || role.value === "SUPER_ADMIN");

const filteredServices = computed(() => filterServicesFuzzy(services.value, q.value));

function domainPath(domainKind: string): string {
  const target = service.value || services.value[0]?.name;
  if (!target) return "/services";
  const slug = domains.find((d) => d.kind === domainKind)?.slug ?? domainKind.toLowerCase();
  return `/svc/${target}/${slug}`;
}

function isGlobalActive(prefix: string): boolean {
  return route.path === prefix || route.path.startsWith(`${prefix}/`);
}

async function toggleServiceMenu() {
  serviceMenuOpen.value = !serviceMenuOpen.value;
  if (serviceMenuOpen.value) {
    adminOpen.value = false;
    highlightedIndex.value = 0;
    await nextTick();
    serviceSearchInput.value?.focus();
  }
}

function closeServiceMenu() {
  serviceMenuOpen.value = false;
  q.value = "";
}

async function selectService(serviceName: string) {
  const slug = domains.find((d) => d.kind === kind.value)?.slug ?? "transaction";
  const targetSlug = isServiceRoute.value ? slug : "transaction";
  closeServiceMenu();
  await router.push(`/svc/${serviceName}/${targetSlug}`);
}

function onServiceSearchKeydown(event: KeyboardEvent) {
  const total = filteredServices.value.length;
  if (event.key === "Escape") {
    event.preventDefault();
    closeServiceMenu();
    return;
  }
  if (!total) return;
  if (event.key === "ArrowDown") {
    event.preventDefault();
    highlightedIndex.value = (highlightedIndex.value + 1) % total;
  } else if (event.key === "ArrowUp") {
    event.preventDefault();
    highlightedIndex.value = (highlightedIndex.value - 1 + total) % total;
  } else if (event.key === "Enter") {
    event.preventDefault();
    const target = filteredServices.value[highlightedIndex.value] ?? filteredServices.value[0];
    if (target) {
      void selectService(target.name);
    }
  }
}

function handleDocumentClick(event: MouseEvent) {
  const target = event.target as Node | null;
  if (serviceMenuOpen.value && servicePickerRef.value && target && !servicePickerRef.value.contains(target)) {
    closeServiceMenu();
  }
  if (adminOpen.value && adminPopRef.value && target && !adminPopRef.value.contains(target)) {
    adminOpen.value = false;
  }
}

const shellLoaded = ref(false);

async function load(force = false) {
  if (!force && shellLoaded.value) return;
  try {
    const account = await api<{ userAccount: string; role: string }>("/me");
    me.value = account.userAccount;
    role.value = account.role;
  } catch {
    shellLoaded.value = false;
    // 会话失效时记住当前页，登录后回到原处而不是落回首页
    await router.push({ path: "/login", query: { redirect: route.fullPath } });
    return;
  }
  const [svcList, profile] = await Promise.all([
    api<ServiceRow[]>("/services"),
    api<{ timezone: string }>("/platform"),
  ]);
  services.value = svcList;
  timezone.value = profile.timezone;
  shellLoaded.value = true;
}

function handleGlobalKeydown(event: KeyboardEvent) {
  if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === "k") {
    event.preventDefault();
    void toggleServiceMenu();
  }
}

async function logout() {
  try {
    await api("/logout", { method: "POST" });
  } finally {
    shellLoaded.value = false;
    await router.push("/login");
  }
}

watch(q, () => {
  highlightedIndex.value = 0;
});

onMounted(() => {
  void load(true);
  if (typeof document !== "undefined") {
    document.addEventListener("mousedown", handleDocumentClick);
    document.addEventListener("keydown", handleGlobalKeydown);
  }
});

onUnmounted(() => {
  if (typeof document !== "undefined") {
    document.removeEventListener("mousedown", handleDocumentClick);
    document.removeEventListener("keydown", handleGlobalKeydown);
  }
});

watch(() => route.path, () => {
  closeServiceMenu();
  adminOpen.value = false;
});
</script>
