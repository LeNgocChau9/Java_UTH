"use client";

function formatDob(dateStr?: string | null): string {
  if (!dateStr || dateStr === "2006-08-17") return "Chưa cập nhật";
  const trimmed = dateStr.trim();
  if (/^\d{4}-\d{2}-\d{2}$/.test(trimmed)) {
    const [y, m, d] = trimmed.split("-");
    return `${d}/${m}/${y}`;
  }
  return trimmed;
}

function cleanAvatarUrl(raw?: string | null): string {
  if (!raw) return "";
  const trimmed = raw.trim();
  try {
    // 1. Regex bóc tách imgurl từ Google Images / Google Search
    const imgurlMatch = trimmed.match(/[?&]imgurl=([^&]+)/i);
    if (imgurlMatch && imgurlMatch[1]) {
      return decodeURIComponent(imgurlMatch[1]);
    }
    // 2. Google redirect (url=)
    if (trimmed.includes("google.") && trimmed.includes("url=")) {
      const urlMatch = trimmed.match(/[?&]url=([^&]+)/i);
      if (urlMatch && urlMatch[1]) {
        return decodeURIComponent(urlMatch[1]);
      }
    }
    if (trimmed.includes("google.com/imgres") || trimmed.includes("imgurl=")) {
      const urlObj = new URL(trimmed);
      const imgurl = urlObj.searchParams.get("imgurl");
      if (imgurl) {
        return decodeURIComponent(imgurl);
      }
    }
  } catch {}
  return trimmed;
}


import { useState, useCallback, useEffect } from "react";
import Link from "next/link";
import Image from "next/image";
import { usePathname } from "next/navigation";
import {
  LayoutDashboard,
  History,
  Calendar,
  Mail,
  ShieldCheck,
  Hash,
  Eye,
  EyeOff,
  Archive,
  FileText,
  FileCode2,
  Sparkles,
  AlertTriangle,
  Inbox,
  Clock,
  CheckCircle,
  Scroll,
  BarChart2,
  LayoutTemplate,
  GitFork,
  Users,
  Settings,
  Activity,
  ChevronDown,
  ChevronRight,
  LogOut,
  Bell,
  Menu,
  X,
  User,
  ShieldAlert,
  KeyRound,
  FolderGit2,
  RefreshCw,
  UserCog,
  Check,
  ExternalLink,
  Sun,
  Moon,
  PanelLeftClose,
  PanelLeftOpen,
  Building2,
} from "lucide-react";
import { useSession } from "@/hooks/useSession";
import { useRouter } from "next/navigation";
import { templateService, type DriftAlertNotificationItem } from "@/services/templateService";
import { notificationService, type NotificationItem } from "@/services/notificationService";
import { repoService, type GitHubConnectionStatusItem } from "@/services/repoService";
import { listEnterprises } from "@/services/adminService";
import { getAdminEnterpriseScope, setAdminEnterpriseScope } from "@/services/apiClient";
import type { EnterpriseItem } from "@/types/auth";
import {
  refreshSession,
  updateCurrentUserProfile,
  login as loginAccount,
  getSavedAccounts,
  switchToSavedAccount,
  removeSavedAccount,
  type SavedAccountEntry,
} from "@/services/authService";
import { FloatingChatBot } from "@/components/chat/FloatingChatBot";
import { LanguageSwitcher } from "@/components/shared/LanguageSwitcher";

type AppRole = "DEVELOPER" | "STAFF" | "MANAGER" | "TECH_LEAD" | "ADMIN";

interface NavItem {
  href: string;
  label: string;
  icon: React.ReactNode;
  roles: AppRole[];
  children?: { href: string; label: string; roles?: AppRole[] }[];
}

const NAV: NavItem[] = [
  {
    href: "/dashboard",
    label: "Tổng quan",
    icon: <LayoutDashboard size={16} />,
    roles: ["DEVELOPER", "STAFF", "MANAGER", "TECH_LEAD", "ADMIN"],
  },
  {
    href: "/nhat-ky-thay-doi",
    label: "Nhật Ký",
    icon: <History size={16} />,
    roles: ["DEVELOPER", "STAFF", "MANAGER", "TECH_LEAD", "ADMIN"],
    children: [
      { href: "/nhat-ky-thay-doi", label: "Nhật ký thay đổi", roles: ["DEVELOPER", "STAFF", "MANAGER", "TECH_LEAD", "ADMIN"] },
      { href: "/nhat-ky-he-thong", label: "Nhật ký kiểm toán", roles: ["ADMIN"] },
      { href: "/nhat-ky-chat-ai", label: "Nhật ký chat AI", roles: ["ADMIN"] },
    ],
  },
  {
    href: "/kho-luu-tru",
    label: "Kho lưu trữ",
    icon: <Archive size={16} />,
    roles: ["DEVELOPER", "TECH_LEAD", "ADMIN"],
  },
  {
    href: "/workspace",
    label: "Workspace",
    icon: <FolderGit2 size={16} />,
    roles: ["DEVELOPER", "TECH_LEAD", "ADMIN"],
  },
  {
    href: "/tai-lieu-cua-toi",
    label: "Tài liệu",
    icon: <FileText size={16} />,
    roles: ["DEVELOPER", "STAFF", "TECH_LEAD"],
    children: [
      { href: "/tai-lieu-cua-toi", label: "Tất cả tài liệu", roles: ["DEVELOPER", "STAFF", "TECH_LEAD"] },
      { href: "/khoang-trong-tai-lieu", label: "Tài Liệu Còn Trống", roles: ["DEVELOPER", "STAFF", "TECH_LEAD"] },
      { href: "/co-so-tri-thuc", label: "Context AI Repository", roles: ["DEVELOPER", "STAFF", "TECH_LEAD", "ADMIN"] },
      { href: "/tai-lieu-cong-khai", label: "Tài liệu công khai", roles: ["DEVELOPER", "STAFF", "MANAGER", "TECH_LEAD", "ADMIN"] },
    ],
  },
  {
    href: "/cay-ma-nguon",
    label: "Mã Nguồn",
    icon: <GitFork size={16} />,
    roles: ["DEVELOPER", "STAFF", "TECH_LEAD"],
    children: [
      { href: "/cay-ma-nguon", label: "Cây thư mục", roles: ["DEVELOPER", "STAFF", "TECH_LEAD"] },
      { href: "/do-thi-lien-ket", label: "Đồ thị liên kết", roles: ["TECH_LEAD"] },
    ],
  },
  {
    href: "/yeu-cau-sinh-tai-lieu",
    label: "AI",
    icon: <Sparkles size={16} />,
    roles: ["DEVELOPER"],
  },
  {
    href: "/canh-bao-sai-lech",
    label: "Cảnh báo",
    icon: <AlertTriangle size={16} />,
    roles: ["DEVELOPER", "STAFF"],
  },
  {
    href: "/hang-doi-xem-xet",
    label: "Hàng đợi xem xét",
    icon: <Inbox size={16} />,
    roles: ["STAFF"],
  },
  {
    href: "/lich-su-xem-xet",
    label: "Lịch sử xem xét",
    icon: <Clock size={16} />,
    roles: ["STAFF"],
  },
  {
    href: "/tai-lieu-cong-khai",
    label: "Tài liệu công khai",
    icon: <FileText size={16} />,
    roles: ["MANAGER", "ADMIN"],
  },
  {
    href: "/trung-tam-phe-duyet",
    label: "Phê duyệt tài liệu",
    icon: <CheckCircle size={16} />,
    roles: ["MANAGER", "ADMIN"],
  },
  {
    href: "/chinh-sach-phe-duyet",
    label: "Chính sách phê duyệt",
    icon: <Scroll size={16} />,
    roles: ["MANAGER", "ADMIN"],
  },
  {
    href: "/dashboard-chat-luong",
    label: "Dashboard",
    icon: <BarChart2 size={16} />,
    roles: ["TECH_LEAD"],
  },
  {
    href: "/quan-ly-template",
    label: "Quản lý Template",
    icon: <LayoutTemplate size={16} />,
    roles: ["TECH_LEAD"],
  },
  {
    href: "/quan-tri-nguoi-dung",
    label: "Người Dùng",
    icon: <Users size={16} />,
    roles: ["MANAGER", "ADMIN"],
    children: [
      { href: "/uy-quyen-phe-duyet", label: "Ủy quyền phê duyệt", roles: ["MANAGER", "ADMIN"] },
      { href: "/quan-tri-nguoi-dung", label: "Người dùng", roles: ["ADMIN"] },
    ],
  },
  {
    href: "/cai-dat",
    label: "Cài đặt",
    icon: <Settings size={16} />,
    roles: ["DEVELOPER", "TECH_LEAD", "ADMIN", "STAFF", "MANAGER"],
  },
  {
    href: "/giam-sat-suc-khoe",
    label: "Giám sát hệ thống",
    icon: <Activity size={16} />,
    roles: ["ADMIN"],
  },
];

function SidebarNavItem({
  item,
  currentPath,
  roleSet,
}: {
  item: NavItem;
  currentPath: string;
  roleSet?: Set<AppRole>;
}) {
  const visibleChildren = item.children?.filter((c) =>
    c.roles && roleSet ? c.roles.some((r) => roleSet.has(r)) : true
  );
  const isActive =
    currentPath === item.href ||
    (visibleChildren?.some((c) => c.href === currentPath) ?? false);
  const hasMultipleChildren = Boolean(visibleChildren && visibleChildren.length > 1);
  const singleChild = visibleChildren && visibleChildren.length === 1 ? visibleChildren[0] : null;
  const [open, setOpen] = useState(isActive);

  const baseClass =
    "flex items-center gap-2.5 px-3 py-2 text-[13px] font-medium rounded-[8px] w-full transition-all duration-150 cursor-pointer select-none";
  const activeClass = "bg-[#eaf6ef] text-[#07543f] font-semibold border border-[#b8dec5]";
  const inactiveClass = "text-[#475569] hover:bg-[#edf5ef] hover:text-[#17231c]";

  if (singleChild) {
    return (
      <Link href={singleChild.href} className={`${baseClass} ${isActive ? activeClass : inactiveClass}`}>
        {item.icon}
        {singleChild.label}
      </Link>
    );
  }

  if (hasMultipleChildren) {
    return (
      <div>
        <button
          type="button"
          onClick={() => setOpen((v) => !v)}
          className={`${baseClass} ${isActive ? activeClass : inactiveClass} justify-between`}
        >
          <span className="flex items-center gap-2.5">
            {item.icon}
            {item.label}
          </span>
          {open ? <ChevronDown size={14} /> : <ChevronRight size={14} />}
        </button>
        {open && (
          <div className="ml-[22px] mt-1 border-l-2 border-[#e2e8f0] pl-2.5 space-y-1">
            {visibleChildren!.map((child) => (
              <Link
                key={child.href}
                href={child.href}
                className={`block px-2.5 py-1.5 text-[13px] rounded-[6px] transition-colors ${currentPath === child.href
                  ? "text-[#07543f] font-semibold bg-[#eaf6ef]"
                  : "text-[#64748b] hover:text-[#17231c] hover:bg-[#edf5ef]"
                  }`}
              >
                {child.label}
              </Link>
            ))}
          </div>
        )}
      </div>
    );
  }

  return (
    <Link href={item.href} className={`${baseClass} ${isActive ? activeClass : inactiveClass}`}>
      {item.icon}
      {item.label}
    </Link>
  );
}

function SidebarSection({
  title,
  children,
}: {
  title: string;
  children: React.ReactNode;
}) {
  return (
    <div className="mb-2">
      <p className="px-3 py-1.5 text-[11px] font-bold uppercase tracking-[0.06em] text-[#94a3b8]">
        {title}
      </p>
      <div className="space-y-1">{children}</div>



    </div>
  );
}

export function AppShell({ children }: { children: React.ReactNode }) {
  const { ready, signedIn, user, roles, clearSession } = useSession();
  const pathname = usePathname();
  const router = useRouter();

  useEffect(() => {
    if (ready && !signedIn) {
      router.replace("/login");
    }
  }, [ready, signedIn, router]);
  const [sidebarOpen, setSidebarOpen] = useState(false);
  // Desktop sidebar collapse state
  const [desktopSidebarHidden, setDesktopSidebarHidden] = useState(false);

  useEffect(() => {
    if (typeof window !== "undefined") {
      const savedCollapse = localStorage.getItem("livingdocs_sidebar_collapsed");
      if (savedCollapse === "true") {
        setDesktopSidebarHidden(true);
      }
    }
  }, []);

  const toggleDesktopSidebar = () => {
    setDesktopSidebarHidden((prev) => {
      const next = !prev;
      if (typeof window !== "undefined") {
        localStorage.setItem("livingdocs_sidebar_collapsed", String(next));
      }
      return next;
    });
  };

  // Dark Mode Theme State
  const [isDark, setIsDark] = useState(false);

  useEffect(() => {
    if (typeof window !== "undefined") {
      const savedTheme = localStorage.getItem("livingdocs_theme");
      const prefersDark = window.matchMedia("(prefers-color-scheme: dark)").matches;
      if (savedTheme === "dark" || (!savedTheme && prefersDark)) {
        setIsDark(true);
        document.documentElement.classList.add("dark");
      } else {
        setIsDark(false);
        document.documentElement.classList.remove("dark");
      }
    }
  }, []);

  const toggleTheme = () => {
    setIsDark((prev) => {
      const next = !prev;
      if (typeof window !== "undefined") {
        if (next) {
          document.documentElement.classList.add("dark");
          localStorage.setItem("livingdocs_theme", "dark");
        } else {
          document.documentElement.classList.remove("dark");
          localStorage.setItem("livingdocs_theme", "light");
        }
      }
      return next;
    });
  };

  const [notifOpen, setNotifOpen] = useState(false);
  const [notifTab, setNotifTab] = useState<"alerts" | "ai" | "all">("alerts");

  // Cảnh báo sai lệch (Drift Alerts) & Thông báo ZAZA AI cho chuông thông báo
  const [driftSummary, setDriftSummary] = useState<{
    pendingCount: number;
    recentAlerts: DriftAlertNotificationItem[];
  }>({ pendingCount: 0, recentAlerts: [] });
  const [appNotifications, setAppNotifications] = useState<NotificationItem[]>([]);
  const [notifUnreadCount, setNotifUnreadCount] = useState(0);
  const [loadingAlerts, setLoadingAlerts] = useState(false);

  const fetchNotifications = useCallback(async () => {
    try {
      const res = await notificationService.getNotifications({ unreadOnly: false, limit: 50 });
      setAppNotifications(res.notifications);
      setNotifUnreadCount(Number(res.unreadCount || 0));
    } catch {
      // fallback nhẹ nhàng nếu chưa kết nối backend
    }
  }, []);

  const fetchDriftAlerts = useCallback(async () => {
    try {
      setLoadingAlerts(true);
      const summary = await templateService.getDriftAlertSummary();
      if (summary) {
        setDriftSummary({
          pendingCount: Number(summary.pendingCount || 0),
          recentAlerts: Array.isArray(summary.recentAlerts) ? summary.recentAlerts : [],
        });
      }
    } catch {
      // fallback nhẹ nhàng nếu chưa kết nối backend
    } finally {
      setLoadingAlerts(false);
    }
  }, []);

  const handleMarkNotificationRead = useCallback(async (notif: NotificationItem) => {
    try {
      if (!notif.isRead) {
        const res = await notificationService.markAsRead(notif.notificationId);
        setNotifUnreadCount(res.unreadCount);
        setAppNotifications((prev) =>
          prev.map((item) =>
            item.notificationId === notif.notificationId ? { ...item, isRead: true } : item
          )
        );
      }
    } catch {
      // ignore transient error
    }
    setNotifOpen(false);
    if (notif.type === "AI_VIOLATION_ALERT") {
      router.push("/nhat-ky-chat-ai");
      return;
    }
    if (notif.type === "ZAZA_CHAT_SUCCESS" || notif.type === "AI_CHAT_RESTORED") {
      window.dispatchEvent(
        new CustomEvent("livingdocs:open_zaza_chat", {
          detail: { conversationId: notif.referenceId ?? null },
        })
      );
    }
  }, [router]);

  const handleMarkAllNotificationsRead = useCallback(async () => {
    try {
      const res = await notificationService.markAllAsRead();
      setNotifUnreadCount(res.unreadCount);
      setAppNotifications((prev) => prev.map((item) => ({ ...item, isRead: true })));
    } catch {
      // ignore transient error
    }
  }, []);

  const totalBellCount = driftSummary.pendingCount + notifUnreadCount;
  const aiReplyNotifications = appNotifications.filter((item) => item.type === "ZAZA_CHAT_SUCCESS");
  const systemNotifications = appNotifications.filter((item) => item.type !== "ZAZA_CHAT_SUCCESS");
  const systemUnreadCount =
    systemNotifications.filter((item) => !item.isRead).length + driftSummary.pendingCount;
  const aiUnreadCount = aiReplyNotifications.filter((item) => !item.isRead).length;
  const activeWarningNotif =
    appNotifications.find((item) => !item.isRead && item.type === "AI_USAGE_WARNING") ?? null;

  useEffect(() => {
    if (!ready || !signedIn) {
      setDriftSummary({ pendingCount: 0, recentAlerts: [] });
      setAppNotifications([]);
      setNotifUnreadCount(0);
      return;
    }

    fetchDriftAlerts();
    fetchNotifications();
    const interval = setInterval(() => {
      fetchDriftAlerts();
      fetchNotifications();
    }, 20000);

    // Real-Time Server-Sent Events (SSE) cho chuông thông báo (ZAZA AI + Drift Alerts)
    let eventSource: EventSource | null = null;
    try {
      const sseUrl = "/api/notifications/stream";
      eventSource = new EventSource(sseUrl);
      eventSource.addEventListener("drift-alert", () => {
        fetchDriftAlerts();
      });
      eventSource.addEventListener("notification", () => {
        fetchNotifications();
      });
      eventSource.onerror = () => {
        eventSource?.close();
      };
    } catch {
      // Fallback silently to polling
    }

    return () => {
      clearInterval(interval);
      if (eventSource) eventSource.close();
    };
  }, [ready, signedIn, user?.userId, fetchDriftAlerts, fetchNotifications]);

  // Modal cảnh báo hết phiên & gia hạn quyền
  const [showSessionModal, setShowSessionModal] = useState(false);
  const [extendingSession, setExtendingSession] = useState(false);
  const [extendError, setExtendError] = useState<string | null>(null);

  useEffect(() => {
    const onSessionExpired = () => {
      setShowSessionModal(true);
      setExtendError(null);
    };
    window.addEventListener("livingdocs:session_expired", onSessionExpired);
    return () => {
      window.removeEventListener("livingdocs:session_expired", onSessionExpired);
    };
  }, []);

  const handleExtendSession = async () => {
    try {
      setExtendingSession(true);
      setExtendError(null);
      await refreshSession();
      if (typeof window !== "undefined") { sessionStorage.setItem("livingdocs:github_renew_success", "true"); }
      setShowSessionModal(false);
      window.location.reload();
    } catch {
      // Nếu không gia hạn được ngầm (ví dụ token cũ/GitHub OAuth cần cấp lại), chuyển hướng đăng nhập lại GitHub để lấy token tươi mới
      const currentToken = typeof window !== "undefined" ? localStorage.getItem("livingdocs_access_token") || "" : "";
      const target = typeof window !== "undefined" ? window.location.pathname : "/dashboard";
      setShowSessionModal(false);
      if (currentToken) {
        window.location.assign(`/api/auth/github?mode=link&redirect=${encodeURIComponent(target)}&token=${encodeURIComponent(currentToken)}`);
      } else {
        setShowGitHubModal(true);
      }
    } finally {
      setExtendingSession(false);
    }
  };

  useEffect(() => {
    if (typeof window !== "undefined") {
      const saved = localStorage.getItem("ld_project_banner");
      if (saved) setBannerUrl(saved);
    }
  }, []);

  // Modal xem chi tiết hồ sơ người dùng & Chuyển nhanh tài khoản
  const [showDetailModal, setShowDetailModal] = useState(false);
  const [showGitHubModal, setShowGitHubModal] = useState(false);
  const [groupGithubConn, setGroupGithubConn] = useState<GitHubConnectionStatusItem | null>(null);
  const [dismissedConnId, setDismissedConnId] = useState<number | null>(null);
  const [showPatInputInModal, setShowPatInputInModal] = useState(false);
  const [patTokenInput, setPatTokenInput] = useState("");
  const [patSubmitting, setPatSubmitting] = useState(false);
  const [confirmUnlinkGroup, setConfirmUnlinkGroup] = useState(false);
  const [unlinkingGroup, setUnlinkingGroup] = useState(false);
  const [githubModalMsg, setGithubModalMsg] = useState<{ ok: boolean; text: string } | null>(null);
  const [showSwitchAccountModal, setShowSwitchAccountModal] = useState(false);
  const [savedAccounts, setSavedAccounts] = useState<SavedAccountEntry[]>([]);
  const [switchEmail, setSwitchEmail] = useState("");
  const [switchPassword, setSwitchPassword] = useState("");
  const [showSwitchPassword, setShowSwitchPassword] = useState(false);
  const [showOldPassword, setShowOldPassword] = useState(false);
  const [showNewPassword, setShowNewPassword] = useState(false);
  const [switchingAccount, setSwitchingAccount] = useState(false);
  const [switchError, setSwitchError] = useState<string | null>(null);

  const openSwitchAccountModal = () => {
    setSavedAccounts(getSavedAccounts());
    setSwitchEmail("");
    setSwitchPassword("");
    setShowSwitchPassword(false);
    setSwitchError(null);
    setShowDetailModal(false);
    setShowSwitchAccountModal(true);
  };

  const handleQuickSwitch = (entry: SavedAccountEntry) => {
    switchToSavedAccount(entry);
    setShowSwitchAccountModal(false);
    window.location.assign("/dashboard");
  };

  const handleRemoveSavedAccount = (emailOrId: string | number, e: React.MouseEvent) => {
    e.stopPropagation();
    removeSavedAccount(emailOrId);
    setSavedAccounts(getSavedAccounts());
  };

  const handleAddAndSwitchAccount = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!switchEmail.trim() || !switchPassword) {
      setSwitchError("Vui lòng nhập đầy đủ Email và Mật khẩu.");
      return;
    }
    try {
      setSwitchingAccount(true);
      setSwitchError(null);
      await loginAccount({
        email: switchEmail.trim(),
        password: switchPassword,
      });
      setShowSwitchAccountModal(false);
      window.location.assign("/dashboard");
    } catch (err: any) {
      setSwitchError(err.response?.data?.message || "Email hoặc mật khẩu không chính xác!");
    } finally {
      setSwitchingAccount(false);
    }
  };
  const [bannerUrl, setBannerUrl] = useState<string>("/project-cover.png");

  // Modal đổi thông tin cá nhân & mật khẩu
  const [showProfileModal, setShowProfileModal] = useState(false);
  const [profileDob, setProfileDob] = useState("");
  const [profileBio, setProfileBio] = useState("");
  const [profileFullName, setProfileFullName] = useState("");
  const [profileAvatarUrl, setProfileAvatarUrl] = useState("");
  const [profileOldPassword, setProfileOldPassword] = useState("");
  const [profileNewPassword, setProfileNewPassword] = useState("");
  const [updatingProfile, setUpdatingProfile] = useState(false);
  const [profileSuccessMsg, setProfileSuccessMsg] = useState<string | null>(null);
  const [profileErrorMsg, setProfileErrorMsg] = useState<string | null>(null);

  const openProfileModal = () => {
    setProfileFullName(user?.fullName || "");
    setProfileAvatarUrl(user?.avatarUrl || "");
    const savedDob = typeof window !== "undefined" ? localStorage.getItem("ld_user_dob_" + (user?.userId || "me")) : "";
    const savedBio = typeof window !== "undefined" ? localStorage.getItem("ld_user_bio_" + (user?.userId || "me")) : "";
    const storedDob = savedDob === "2006-08-17" ? "" : savedDob;
    setProfileDob(user?.dateOfBirth || storedDob || "");
    setProfileBio(user?.bio || savedBio || "");
    setProfileOldPassword("");
    setProfileNewPassword("");
    setProfileSuccessMsg(null);
    setProfileErrorMsg(null);
    setShowProfileModal(true);
  };

  const handleSaveProfile = async (e: React.FormEvent) => {
    e.preventDefault();
    try {
      setUpdatingProfile(true);
      setProfileErrorMsg(null);
      setProfileSuccessMsg(null);

      if (typeof window !== "undefined") {
        if (profileDob) localStorage.setItem("ld_user_dob_" + (user?.userId || "me"), profileDob);
        if (profileBio) localStorage.setItem("ld_user_bio_" + (user?.userId || "me"), profileBio);
      }
      await updateCurrentUserProfile({
        fullName: profileFullName.trim() || undefined,
        avatarUrl: cleanAvatarUrl(profileAvatarUrl) || undefined,
        dateOfBirth: profileDob || undefined,
        bio: profileBio || undefined,
        oldPassword: profileOldPassword || undefined,
        newPassword: profileNewPassword || undefined,
      });

      setProfileSuccessMsg("Đã cập nhật thông tin thành công!");
      setTimeout(() => {
        setShowProfileModal(false);
        window.location.reload();
      }, 900);
    } catch (err: any) {
      setProfileErrorMsg(err.response?.data?.message || "Cập nhật thất bại. Vui lòng kiểm tra lại mật khẩu cũ!");
    } finally {
      setUpdatingProfile(false);
    }
  };

  const handleLogout = useCallback(() => {
    clearSession();
    setShowSessionModal(false);
    router.push("/login");
  }, [clearSession, router]);

  const roleSet = new Set(roles as AppRole[]);
  const isAdmin = roleSet.has("ADMIN");
  const effectiveUserEnterpriseId = user?.enterpriseId ?? user?.workspaceId ?? null;
  const isUnassignedNonAdmin = ready && signedIn && !isAdmin && !effectiveUserEnterpriseId;

  // Phạm vi doanh nghiệp tùy chọn cho ADMIN (gửi header X-Enterprise-Id qua apiClient)
  const [adminEnterprises, setAdminEnterprises] = useState<EnterpriseItem[]>([]);
  const [adminScopeId, setAdminScopeId] = useState<number | null>(null);

  const loadAdminEnterprises = useCallback(async () => {
    if (!ready || !signedIn || !isAdmin) return;
    try {
      const list = await listEnterprises();
      setAdminEnterprises(list);
      const saved = getAdminEnterpriseScope();
      if (saved && list.some((ent) => ent.enterpriseId === saved)) {
        setAdminScopeId(saved);
      } else {
        if (saved) setAdminEnterpriseScope(null);
        setAdminScopeId(null);
      }
    } catch {
      // ignore if user does not have admin permission
    }
  }, [ready, signedIn, isAdmin]);

  useEffect(() => {
    void loadAdminEnterprises();
    if (!isAdmin) return;
    const onChanged = () => {
      void loadAdminEnterprises();
    };
    window.addEventListener("livingdocs:enterprises_changed", onChanged);
    return () => {
      window.removeEventListener("livingdocs:enterprises_changed", onChanged);
    };
  }, [isAdmin, loadAdminEnterprises]);

  const handleAdminScopeChange = (rawVal: string) => {
    const nextId = rawVal ? Number(rawVal) : null;
    setAdminEnterpriseScope(nextId);
    setAdminScopeId(nextId);
    if (typeof window !== "undefined") {
      window.localStorage.removeItem("livingdocs_selected_repo_id");
      window.localStorage.removeItem("selected_repository_id");
      window.location.reload();
    }
  };

  const canManageGroupGithub =
    roleSet.has("ADMIN") || roleSet.has("MANAGER") || roleSet.has("TECH_LEAD");
  const activeWorkspaceId =
    adminScopeId ?? getAdminEnterpriseScope() ?? effectiveUserEnterpriseId ?? undefined;

  const loadGroupGithubConn = useCallback(async () => {
    if (!ready || !signedIn || isUnassignedNonAdmin) {
      setGroupGithubConn(null);
      return;
    }
    try {
      const list = await repoService.getConnections(activeWorkspaceId);
      const picked =
        list.find((c) => !c.valid) ??
        list[0] ??
        null;
      setGroupGithubConn(picked);
      if (picked && typeof window !== "undefined") {
        const dismissed =
          window.sessionStorage.getItem(`ld_gh_token_alert_dismissed_${picked.connectionId}`) === "1";
        setDismissedConnId(dismissed && !picked.valid ? picked.connectionId : null);
      } else {
        setDismissedConnId(null);
      }
    } catch {
      // ignore transient error
    }
  }, [ready, signedIn, isUnassignedNonAdmin, activeWorkspaceId]);

  useEffect(() => {
    void loadGroupGithubConn();
    const onChanged = () => {
      void loadGroupGithubConn();
    };
    const onOpenModal = () => {
      setGithubModalMsg(null);
      setConfirmUnlinkGroup(false);
      setShowGitHubModal(true);
      void loadGroupGithubConn();
    };
    window.addEventListener("livingdocs:github_connection_changed", onChanged);
    window.addEventListener("livingdocs:open_github_modal", onOpenModal);
    return () => {
      window.removeEventListener("livingdocs:github_connection_changed", onChanged);
      window.removeEventListener("livingdocs:open_github_modal", onOpenModal);
    };
  }, [loadGroupGithubConn]);

  const startGithubOAuthLink = (forceLogin: boolean) => {
    const token =
      typeof window !== "undefined"
        ? localStorage.getItem("livingdocs_access_token") ||
          localStorage.getItem("ld_access_token") ||
          ""
        : "";
    const target = typeof window !== "undefined" ? window.location.pathname : "/dashboard";
    const forceQuery = forceLogin ? "&forceLogin=true" : "";
    window.location.assign(
      `/api/auth/github?mode=link${forceQuery}&redirect=${encodeURIComponent(target)}&token=${encodeURIComponent(token)}`
    );
  };

  const handleDismissGlobalTokenAlert = () => {
    if (!groupGithubConn) return;
    if (typeof window !== "undefined") {
      window.sessionStorage.setItem(`ld_gh_token_alert_dismissed_${groupGithubConn.connectionId}`, "1");
    }
    setDismissedConnId(groupGithubConn.connectionId);
  };

  const handleUnlinkGroupGithub = async () => {
    try {
      setUnlinkingGroup(true);
      setGithubModalMsg(null);
      await repoService.unlinkGroupGithub(activeWorkspaceId);
      setConfirmUnlinkGroup(false);
      setGroupGithubConn(null);
      setGithubModalMsg({
        ok: true,
        text: "Đã hủy liên kết GitHub cũ của nhóm và đóng băng toàn bộ tài liệu liên quan. Bạn có thể kết nối tài khoản GitHub mới ngay bên dưới.",
      });
      if (typeof window !== "undefined") {
        window.dispatchEvent(new CustomEvent("livingdocs:github_connection_changed"));
      }
    } catch (err: unknown) {
      const msg = err instanceof Error ? err.message : "Không thể hủy liên kết GitHub của nhóm.";
      setGithubModalMsg({ ok: false, text: msg });
    } finally {
      setUnlinkingGroup(false);
    }
  };

  const handleSavePatToken = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!patTokenInput.trim()) {
      setGithubModalMsg({ ok: false, text: "Vui lòng nhập Personal Access Token GitHub." });
      return;
    }
    try {
      setPatSubmitting(true);
      setGithubModalMsg(null);
      const updated = await repoService.connectGroupPat(patTokenInput.trim(), activeWorkspaceId);
      setGroupGithubConn(updated);
      setPatTokenInput("");
      setShowPatInputInModal(false);
      if (typeof window !== "undefined") {
        window.sessionStorage.removeItem(`ld_gh_token_alert_dismissed_${updated.connectionId}`);
        window.dispatchEvent(new CustomEvent("livingdocs:github_connection_changed"));
      }
      setDismissedConnId(null);
      setGithubModalMsg({
        ok: true,
        text: `Đã cập nhật kết nối GitHub nhóm @${updated.githubUsername} bằng Personal Access Token.`,
      });
    } catch (err: unknown) {
      const msg = err instanceof Error ? err.message : "Token GitHub không hợp lệ hoặc đã hết hạn.";
      setGithubModalMsg({ ok: false, text: msg });
    } finally {
      setPatSubmitting(false);
    }
  };

  const isGroupConnOwner =
    Boolean(groupGithubConn) &&
    user?.userId != null &&
    groupGithubConn?.userId === user.userId;
  const showGlobalGithubTokenBanner =
    !isUnassignedNonAdmin &&
    Boolean(groupGithubConn) &&
    groupGithubConn?.valid === false &&
    dismissedConnId !== groupGithubConn?.connectionId;

  const sections: { title: string; role: AppRole; items: NavItem[] }[] = [
    {
      title: "Developer",
      role: "DEVELOPER",
      items: NAV.filter((n) => n.roles.includes("DEVELOPER") && n.href !== "/dashboard" && n.href !== "/nhat-ky-thay-doi"),
    },
    {
      title: "Staff",
      role: "STAFF",
      items: NAV.filter((n) => n.roles.includes("STAFF") && n.href !== "/dashboard" && n.href !== "/nhat-ky-thay-doi"),
    },
    {
      title: "Manager",
      role: "MANAGER",
      items: NAV.filter((n) => n.roles.includes("MANAGER") && n.href !== "/dashboard" && n.href !== "/nhat-ky-thay-doi"),
    },
    {
      title: "Tech Lead",
      role: "TECH_LEAD",
      items: NAV.filter((n) => n.roles.includes("TECH_LEAD") && n.href !== "/dashboard" && n.href !== "/nhat-ky-thay-doi"),
    },
    {
      title: "Admin",
      role: "ADMIN",
      items: NAV.filter((n) => n.roles.includes("ADMIN") && n.href !== "/dashboard" && n.href !== "/nhat-ky-thay-doi"),
    },
  ];

  const seenHrefs = new Set<string>(["/dashboard", "/nhat-ky-thay-doi"]);
  const filteredSections = sections
    .filter((section) => roleSet.has(section.role))
    .map((section) => ({
      ...section,
      items: section.items.filter((item) => {
        if (seenHrefs.has(item.href)) return false;
        seenHrefs.add(item.href);
        return true;
      }),
    }))
    .filter((section) => section.items.length > 0);

  const dashboardItem = NAV.find((n) => n.href === "/dashboard")!;
  const changelogItem = NAV.find((n) => n.href === "/nhat-ky-thay-doi");

  const initials = (() => {
    const src = user?.fullName?.trim() || user?.email || "";
    const parts = src.split(/\s+/).filter(Boolean);
    if (!parts.length) return "LD";
    return parts.slice(0, 2).map((p) => p[0]?.toUpperCase() ?? "").join("");
  })();

  const Sidebar = (
    <aside
      style={{
        width: 240,
        minWidth: 240,
        background: "#ffffff",
        borderRight: "1px solid #e2e8f0",
        display: "flex",
        flexDirection: "column",
        height: "100%",
        overflowY: "auto",
        flexShrink: 0,
      }}
    >
      {/* Brand Header */}
      <div
        style={{
          height: 56,
          boxSizing: "border-box",
          display: "flex",
          alignItems: "center",
          justifyContent: "space-between",
          padding: "0 10px 0 16px",
          borderBottom: "1px solid #e2e8f0",
          background: "#f8fafc",
          flexShrink: 0,
        }}
      >
        <Link
          href="/"
          style={{
            display: "flex",
            alignItems: "center",
            gap: 10,
            textDecoration: "none",
          }}
        >
          <Image
            src="/logo.png"
            alt="LivingDoc Logo"
            width={28}
            height={28}
            className="rounded-lg object-contain shadow-xs"
          />
          <div className="flex flex-col">
            <span style={{ fontWeight: 800, fontSize: 15, color: "#0f172a", lineHeight: 1.1 }}>
              Living<span style={{ color: "#087f5b" }}>Docs</span>
            </span>
            <span style={{ fontSize: 10.5, color: "#64748b", fontWeight: 500 }}>AI Documentation</span>
          </div>
        </Link>
        <button
          type="button"
          onClick={toggleDesktopSidebar}
          style={{
            border: "none",
            background: "transparent",
            color: "#64748b",
            cursor: "pointer",
            padding: "6px",
            borderRadius: "6px",
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
          }}
          className="hover:bg-slate-200 transition-colors"
          title="Thu gọn menu chính bên trái để mở rộng không gian làm việc"
        >
          <PanelLeftClose size={16} />
        </button>
      </div>

      {/* Nav items */}
      <nav style={{ flex: 1, padding: "12px 10px", overflowY: "auto" }}>
        {ready && signedIn && (
          <div style={{ marginBottom: 6, display: "flex", flexDirection: "column", gap: 2 }}>
            <SidebarNavItem item={dashboardItem} currentPath={pathname} roleSet={roleSet} />
            {changelogItem && <SidebarNavItem item={changelogItem} currentPath={pathname} roleSet={roleSet} />}
          </div>
        )}

        {filteredSections.map((section) => (
          <SidebarSection key={section.role} title={section.title}>
            {section.items.map((item) => (
              <SidebarNavItem key={item.href} item={item} currentPath={pathname} roleSet={roleSet} />
            ))}
          </SidebarSection>
        ))}

        {ready && !signedIn && (
          <div className="p-4 rounded-xl bg-[#f8fafc] border border-[#e2e8f0] text-center my-4">
            <p style={{ fontSize: 13, color: "#475569", fontWeight: 500, marginBottom: 10 }}>
              Khám phá đầy đủ tính năng khi đăng nhập
            </p>
            <Link
              href="/login"
              className="ld-btn ld-btn-primary w-full text-[13px] py-1.5"
            >
              Đăng nhập ngay
            </Link>
          </div>
        )}
      </nav>

      {/* User footer */}
      {ready && signedIn && (
        <div
          style={{
            borderTop: "1px solid #e2e8f0",
            padding: "12px",
            background: "#f8fafc",
            flexShrink: 0,
          }}
        >
          <div
            onClick={() => setShowDetailModal(true)}
            title="Nhấn để xem thông tin cá nhân chi tiết"
            style={{
              display: "flex",
              alignItems: "center",
              gap: 10,
              padding: "6px 8px",
              borderRadius: 8,
              cursor: "pointer",
            }}
            className="hover:bg-white transition-all duration-200 border border-transparent hover:border-[#cbd5e1] hover:shadow-xs group"
          >
            {user?.avatarUrl ? (
              <img
                src={user.avatarUrl}
                alt="Avatar"
                referrerPolicy="no-referrer"
                style={{
                  width: 32,
                  height: 32,
                  borderRadius: "50%",
                  objectFit: "cover",
                  flexShrink: 0,
                }}
              />
            ) : (
              <div
                style={{
                  width: 32,
                  height: 32,
                  borderRadius: "50%",
                  background: "#ecfdf5",
                  border: "1px solid #a7f3d0",
                  display: "grid",
                  placeItems: "center",
                  fontSize: 12,
                  fontWeight: 700,
                  color: "#059669",
                  flexShrink: 0,
                }}
              >
                {initials}
              </div>
            )}
            <div style={{ minWidth: 0, flex: 1 }}>
              <p
                style={{
                  fontSize: 13,
                  fontWeight: 600,
                  color: "#0f172a",
                  overflow: "hidden",
                  textOverflow: "ellipsis",
                  whiteSpace: "nowrap",
                  margin: 0,
                }}
              >
                {user?.fullName || user?.email || "Người dùng"}
              </p>
              <p style={{ fontSize: 11, color: "#087f5b", fontWeight: 600, margin: 0 }}>
                {roles[0]?.replace("ROLE_", "") || ""}
              </p>
              <p
                style={{
                  fontSize: 10.5,
                  color: user?.enterpriseName ? "#475569" : isAdmin ? "#64748b" : "#b45309",
                  fontWeight: 500,
                  margin: "1px 0 0",
                  overflow: "hidden",
                  textOverflow: "ellipsis",
                  whiteSpace: "nowrap",
                  display: "flex",
                  alignItems: "center",
                  gap: 3,
                }}
                title={user?.enterpriseName || (isAdmin ? "Quản trị toàn hệ thống" : "Chưa phân nhóm")}
              >
                <Building2 size={10} style={{ flexShrink: 0 }} />
                <span style={{ overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
                  {user?.enterpriseName || (isAdmin ? "Toàn hệ thống" : "Chưa phân DN")}
                </span>
              </p>
            </div>
            <button
              type="button"
              onClick={(e) => {
                e.stopPropagation();
                openSwitchAccountModal();
              }}
              title="Chuyển nhanh tài khoản khác"
              style={{
                width: 28,
                height: 28,
                borderRadius: 6,
                border: "1px solid #cbd5e1",
                background: "#ffffff",
                color: "#087f5b",
                display: "grid",
                placeItems: "center",
                cursor: "pointer",
                flexShrink: 0,
              }}
              className="hover:bg-[#ecfdf5] hover:border-[#087f5b] transition-colors"
            >
              <RefreshCw size={13} />
            </button>
          </div>

        </div>
      )}
    </aside>
  );

  if (!ready || !signedIn) {
    return <div className="min-h-dvh bg-[#f7faf8]" />;
  }

  return (
    <div className="ld-app-shell" style={{ display: "flex", height: "100dvh", overflow: "hidden" }}>
      {/* Desktop sidebar */}
      {!desktopSidebarHidden && (
        <div className="hidden lg:flex" style={{ height: "100%" }}>
          {Sidebar}
        </div>
      )}

      {/* Mobile sidebar overlay */}
      {sidebarOpen && (
        <>
          <div
            onClick={() => setSidebarOpen(false)}
            style={{
              position: "fixed",
              inset: 0,
              background: "rgba(15, 23, 42, 0.4)",
              backdropFilter: "blur(4px)",
              zIndex: 40,
            }}
          />
          <div
            style={{
              position: "fixed",
              top: 0,
              left: 0,
              bottom: 0,
              zIndex: 50,
              display: "flex",
            }}
          >
            {Sidebar}
            <button
              type="button"
              onClick={() => setSidebarOpen(false)}
              style={{
                position: "absolute",
                top: 12,
                right: -40,
                width: 32,
                height: 32,
                background: "#ffffff",
                border: "1px solid #e2e8f0",
                borderRadius: 8,
                display: "grid",
                placeItems: "center",
                color: "#64748b",
                cursor: "pointer",
                boxShadow: "0 2px 6px rgba(0,0,0,0.08)",
              }}
            >
              <X size={16} />
            </button>
          </div>
        </>
      )}

      {/* Main content area */}
      <div style={{ flex: 1, display: "flex", flexDirection: "column", overflow: "hidden", minWidth: 0 }}>
        {/* Top header bar */}
        <header
          style={{
            height: 56,
            boxSizing: "border-box",
            display: "flex",
            alignItems: "center",
            padding: "0 24px",
            gap: 12,
            borderBottom: "1px solid #e2e8f0",
            background: "#f8fafc",
            flexShrink: 0,
          }}
        >
          {/* Mobile menu button */}
          <button
            type="button"
            onClick={() => setSidebarOpen(true)}
            className="lg:!hidden flex items-center justify-center p-1.5 rounded-lg text-slate-500 hover:text-slate-800 hover:bg-slate-100 transition-colors"
            style={{ padding: "6px" }}
          >
            <Menu size={18} />
          </button>

          {/* Desktop Toggle Sidebar Button when hidden */}
          {desktopSidebarHidden && (
            <button
              type="button"
              onClick={toggleDesktopSidebar}
              className="hidden lg:flex items-center gap-1.5 px-2.5 py-1.5 rounded-lg text-slate-600 hover:text-slate-900 hover:bg-slate-200 transition-colors text-xs font-semibold"
              title="Hiện lại thanh menu chính bên trái để xem đầy đủ tính năng"
            >
              <PanelLeftOpen size={16} style={{ color: "#2563eb" }} />
              <span>Hiện Menu</span>
            </button>
          )}

          {/* Mobile logo */}
          <div className="lg:hidden flex items-center gap-2">
            <Image src="/logo.png" alt="Logo" width={26} height={26} className="rounded-md" />
            <span style={{ fontWeight: 800, fontSize: 15, color: "#0f172a" }}>
              Living<span style={{ color: "#087f5b" }}>Docs</span>
            </span>
          </div>

          <div style={{ flex: 1 }} />

          {/* Top navigation links when not signed in */}
          {!signedIn && (
            <div className="hidden md:flex items-center gap-6 mr-4 text-[13px] font-semibold text-[#475569]">
              <Link href="/" className="hover:text-[#087f5b] transition-colors">
                Trang chủ
              </Link>
              <Link href="#tinh-nang" className="hover:text-[#087f5b] transition-colors">
                Tính năng
              </Link>
              <Link href="#quy-trinh" className="hover:text-[#087f5b] transition-colors">
                Quy trình Review
              </Link>
            </div>
          )}

          {/* Admin Enterprise Scope Selector */}
          {ready && signedIn && isAdmin && adminEnterprises.length > 0 && (
            <div
              className="hidden sm:flex items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-2.5 py-1"
              title="Lọc dữ liệu toàn hệ thống theo phạm vi nhóm (chỉ ADMIN)"
            >
              <Building2 size={14} className="shrink-0 text-emerald-700" />
              <select
                aria-label="Phạm vi nhóm"
                value={adminScopeId ? String(adminScopeId) : ""}
                onChange={(e) => handleAdminScopeChange(e.target.value)}
                className="max-w-[180px] cursor-pointer bg-transparent text-xs font-semibold text-slate-700 outline-none"
              >
                <option value="">Tất cả nhóm</option>
                {adminEnterprises.map((ent) => (
                  <option key={ent.enterpriseId} value={String(ent.enterpriseId)}>
                    {ent.name}
                  </option>
                ))}
              </select>
            </div>
          )}

          {/* Nút chuyển đổi Dark / Light Theme */}
          <button
            type="button"
            onClick={toggleTheme}
            className="ld-btn ld-btn-ghost"
            style={{
              padding: "6px 10px",
              borderRadius: 8,
              display: "flex",
              alignItems: "center",
              justifyContent: "center",
            }}
            title={isDark ? "Chuyển sang Giao diện Sáng" : "Chuyển sang Giao diện Tối"}
            aria-label="Chuyển đổi giao diện Sáng / Tối"
          >
            {isDark ? (
              <Sun size={18} className="text-amber-400" />
            ) : (
              <Moon size={18} className="text-slate-600" />
            )}
          </button>

          {/* Language Switcher */}
          <LanguageSwitcher variant="app" isDark={isDark} />

          {/* Notifications Bell */}
          <div style={{ position: "relative" }}>
            <button
              type="button"
              onClick={() => {
                setNotifOpen((v) => !v);
                if (!notifOpen) {
                  fetchDriftAlerts();
                  fetchNotifications();
                }
              }}
              className="ld-btn ld-btn-ghost"
              style={{ padding: "6px 10px", position: "relative", borderRadius: 8 }}
              aria-label={`Thông báo (${totalBellCount})`}
              title={`Thông báo (${notifUnreadCount} ZAZA AI chưa đọc, ${driftSummary.pendingCount} cảnh báo sai lệch)`}
            >
              <Bell size={17} />
              {totalBellCount > 0 && (
                <span
                  style={{
                    position: "absolute",
                    top: -2,
                    right: -2,
                    minWidth: 18,
                    height: 18,
                    padding: "0 5px",
                    background: "#ef4444",
                    color: "#ffffff",
                    fontSize: 10,
                    fontWeight: 700,
                    borderRadius: 9999,
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "center",
                    border: "2px solid #ffffff",
                    boxShadow: "0 2px 4px rgba(239, 68, 68, 0.4)",
                    lineHeight: 1,
                  }}
                >
                  {totalBellCount > 99 ? "99+" : totalBellCount}
                </span>
              )}
            </button>

            {notifOpen && (
              <div
                style={{
                  position: "absolute",
                  top: "calc(100% + 8px)",
                  right: 0,
                  width: 376,
                  maxWidth: "90vw",
                  background: "#ffffff",
                  border: "1px solid #e2e8f0",
                  borderRadius: 10,
                  boxShadow: "0 10px 25px -5px rgba(0,0,0,0.12)",
                  zIndex: 50,
                  overflow: "hidden",
                }}
              >
                <div
                  style={{
                    padding: "12px 16px",
                    borderBottom: "1px solid #f1f5f9",
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    background: "#f8fafc",
                  }}
                >
                  <div style={{ display: "flex", alignItems: "center", gap: 6 }}>
                    <Bell size={15} style={{ color: "#087f5b" }} />
                    <p style={{ fontSize: 13, fontWeight: 700, color: "#0f172a", margin: 0 }}>
                      Thông báo ({totalBellCount})
                    </p>
                  </div>
                  <div style={{ display: "flex", alignItems: "center", gap: 6 }}>
                    {notifUnreadCount > 0 && (
                      <button
                        type="button"
                        onClick={(e) => {
                          e.stopPropagation();
                          void handleMarkAllNotificationsRead();
                        }}
                        className="ld-btn ld-btn-ghost ld-btn-sm"
                        style={{ padding: "2px 6px", fontSize: 11, color: "#087f5b", fontWeight: 600 }}
                        title="Đánh dấu tất cả thông báo ZAZA AI đã đọc"
                      >
                        Đọc tất cả
                      </button>
                    )}
                    <button
                      type="button"
                      onClick={(e) => {
                        e.stopPropagation();
                        fetchDriftAlerts();
                        fetchNotifications();
                      }}
                      className="ld-btn ld-btn-ghost ld-btn-sm"
                      style={{ padding: "2px 6px", fontSize: 11 }}
                      title="Làm mới"
                    >
                      <RefreshCw size={12} className={loadingAlerts ? "animate-spin" : ""} />
                    </button>
                  </div>
                </div>

                {/* Bell Tabs: Cảnh báo / ZAZA AI / Tất cả */}
                <div
                  style={{
                    display: "grid",
                    gridTemplateColumns: "repeat(3, minmax(0, 1fr))",
                    borderBottom: "1px solid #f1f5f9",
                    background: "#ffffff",
                  }}
                >
                  {(
                    [
                      { id: "alerts" as const, label: "Cảnh báo", count: systemUnreadCount },
                      { id: "ai" as const, label: "ZAZA AI", count: aiUnreadCount },
                      { id: "all" as const, label: "Tất cả", count: totalBellCount },
                    ] as const
                  ).map((tab) => {
                    const active = notifTab === tab.id;
                    return (
                      <button
                        key={tab.id}
                        type="button"
                        onClick={(e) => {
                          e.stopPropagation();
                          setNotifTab(tab.id);
                        }}
                        style={{
                          padding: "8px 6px",
                          fontSize: 11.5,
                          fontWeight: active ? 700 : 500,
                          color: active ? "#087f5b" : "#64748b",
                          borderBottom: active ? "2px solid #087f5b" : "2px solid transparent",
                          background: active ? "#f0fdf4" : "transparent",
                          cursor: "pointer",
                          display: "inline-flex",
                          alignItems: "center",
                          justifyContent: "center",
                          gap: 5,
                        }}
                      >
                        <span>{tab.label}</span>
                        {tab.count > 0 && (
                          <span
                            style={{
                              fontSize: 10,
                              fontWeight: 700,
                              padding: "1px 5px",
                              borderRadius: 999,
                              background: tab.id === "alerts" ? "#fee2e2" : "#dcfce7",
                              color: tab.id === "alerts" ? "#b91c1c" : "#047857",
                            }}
                          >
                            {tab.count > 99 ? "99+" : tab.count}
                          </span>
                        )}
                      </button>
                    );
                  })}
                </div>

                <div style={{ maxHeight: 380, overflowY: "auto", padding: 8 }}>
                  {/* System / Security / Group / Warning Notifications (shown on Cảnh báo & Tất cả) */}
                  {(notifTab === "alerts" || notifTab === "all") && systemNotifications.length > 0 && (
                    <div style={{ marginBottom: 10 }}>
                      <div
                        style={{
                          display: "flex",
                          alignItems: "center",
                          gap: 5,
                          padding: "4px 6px",
                          fontSize: 11,
                          fontWeight: 700,
                          color: "#b45309",
                        }}
                      >
                        <ShieldAlert size={12} />
                        <span>Thông báo hệ thống &amp; Cảnh báo ({systemNotifications.filter((n) => !n.isRead).length} chưa đọc)</span>
                      </div>
                      <div style={{ display: "flex", flexDirection: "column", gap: 6 }}>
                        {systemNotifications.map((item) => {
                          const isDanger =
                            item.type === "AI_USAGE_WARNING" ||
                            item.type === "AI_VIOLATION_ALERT" ||
                            item.type === "AI_ACCESS_BLOCKED";
                          return (
                            <button
                              key={item.notificationId}
                              type="button"
                              onClick={() => void handleMarkNotificationRead(item)}
                              style={{
                                width: "100%",
                                textAlign: "left",
                                padding: "9px 11px",
                                borderRadius: 8,
                                border: item.isRead
                                  ? "1px solid #f1f5f9"
                                  : isDanger
                                  ? "1px solid #fca5a5"
                                  : "1px solid #fde68a",
                                background: item.isRead ? "#ffffff" : isDanger ? "#fef2f2" : "#fffbeb",
                                cursor: "pointer",
                                display: "flex",
                                flexDirection: "column",
                                gap: 4,
                              }}
                            >
                              <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 8 }}>
                                <span
                                  style={{
                                    fontSize: 12,
                                    fontWeight: 700,
                                    color: isDanger ? "#991b1b" : "#0f172a",
                                  }}
                                >
                                  {item.title}
                                </span>
                                {!item.isRead && (
                                  <span
                                    style={{
                                      width: 7,
                                      height: 7,
                                      borderRadius: "50%",
                                      background: isDanger ? "#dc2626" : "#d97706",
                                      flexShrink: 0,
                                    }}
                                  />
                                )}
                              </div>
                              <p style={{ fontSize: 11.5, color: "#334155", margin: 0, lineHeight: 1.4 }}>
                                {item.message}
                              </p>
                            </button>
                          );
                        })}
                      </div>
                    </div>
                  )}

                  {/* ZAZA AI Reply Notifications (shown on ZAZA AI & Tất cả) */}
                  {(notifTab === "ai" || notifTab === "all") && aiReplyNotifications.length > 0 && (
                    <div style={{ marginBottom: 10 }}>
                      <div
                        style={{
                          display: "flex",
                          alignItems: "center",
                          justifyContent: "space-between",
                          padding: "4px 6px",
                          fontSize: 11,
                          fontWeight: 700,
                          color: "#047857",
                        }}
                      >
                        <span style={{ display: "inline-flex", alignItems: "center", gap: 5 }}>
                          <Sparkles size={12} />
                          <span>ZAZA AI ({aiUnreadCount} chưa đọc)</span>
                        </span>
                      </div>
                      <div style={{ display: "flex", flexDirection: "column", gap: 6 }}>
                        {aiReplyNotifications.map((item) => (
                          <button
                            key={item.notificationId}
                            type="button"
                            onClick={() => void handleMarkNotificationRead(item)}
                            style={{
                              width: "100%",
                              textAlign: "left",
                              padding: "9px 11px",
                              borderRadius: 8,
                              border: item.isRead ? "1px solid #f1f5f9" : "1px solid #a7f3d0",
                              background: item.isRead ? "#ffffff" : "#ecfdf5",
                              cursor: "pointer",
                              display: "flex",
                              flexDirection: "column",
                              gap: 4,
                            }}
                          >
                            <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 8 }}>
                              <span style={{ fontSize: 12, fontWeight: 700, color: "#0f172a" }}>
                                {item.title}
                              </span>
                              {!item.isRead && (
                                <span
                                  style={{
                                    width: 7,
                                    height: 7,
                                    borderRadius: "50%",
                                    background: "#059669",
                                    flexShrink: 0,
                                  }}
                                />
                              )}
                            </div>
                            <p style={{ fontSize: 11.5, color: "#334155", margin: 0, lineHeight: 1.4 }}>
                              {item.message}
                            </p>
                          </button>
                        ))}
                      </div>
                    </div>
                  )}

                  {notifTab === "ai" && aiReplyNotifications.length === 0 && (
                    <div style={{ padding: 18, textAlign: "center", color: "#64748b", fontSize: 12 }}>
                      <Sparkles size={20} style={{ color: "#10b981", margin: "0 auto 6px" }} />
                      <p style={{ margin: 0, fontWeight: 500 }}>Chưa có thông báo trả lời nào từ ZAZA AI.</p>
                    </div>
                  )}

                  {/* Drift Alerts Section (shown on Cảnh báo & Tất cả) */}
                  {(notifTab === "alerts" || notifTab === "all") && (
                    <>
                      <div
                        style={{
                          display: "flex",
                          alignItems: "center",
                          gap: 5,
                          padding: "4px 6px",
                          fontSize: 11,
                          fontWeight: 700,
                          color: "#b91c1c",
                        }}
                      >
                        <AlertTriangle size={12} />
                        <span>Cảnh báo sai lệch ({driftSummary.pendingCount})</span>
                      </div>

                      {driftSummary.recentAlerts.length === 0 ? (
                        <div style={{ padding: 14, textAlign: "center", color: "#64748b", fontSize: 12 }}>
                          <CheckCircle size={20} style={{ color: "#10b981", margin: "0 auto 6px" }} />
                          <p style={{ margin: 0, fontWeight: 500 }}>Không có cảnh báo sai lệch nào chưa xử lý.</p>
                        </div>
                      ) : (
                        <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
                          {driftSummary.recentAlerts.map((alert) => {
                            const sevColor =
                              alert.severity === "CRITICAL"
                                ? "#ef4444"
                                : alert.severity === "HIGH"
                                ? "#f97316"
                                : alert.severity === "LOW"
                                ? "#64748b"
                                : "#3b82f6";

                            return (
                              <div
                                key={alert.alertId}
                                style={{
                                  padding: "10px 12px",
                                  borderRadius: 8,
                                  border: "1px solid #f1f5f9",
                                  background: "#ffffff",
                                  display: "flex",
                                  flexDirection: "column",
                                  gap: 6,
                                }}
                              >
                                <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between" }}>
                                  <span
                                    style={{
                                      fontSize: 10,
                                      fontWeight: 700,
                                      padding: "2px 6px",
                                      borderRadius: 4,
                                      background: `${sevColor}15`,
                                      color: sevColor,
                                      border: `1px solid ${sevColor}30`,
                                    }}
                                  >
                                    {alert.severity}
                                  </span>
                                  {alert.sourceCommit && (
                                    <span
                                      style={{
                                        fontSize: 10,
                                        fontFamily: "var(--font-mono)",
                                        color: "#64748b",
                                        display: "flex",
                                        alignItems: "center",
                                        gap: 3,
                                      }}
                                    >
                                      Commit: {alert.sourceCommit}
                                    </span>
                                  )}
                                  {alert.sourcePrId && (
                                    <span style={{ fontSize: 11, fontWeight: 600, color: "#2563eb" }}>
                                      PR #{alert.sourcePrId}
                                    </span>
                                  )}
                                </div>

                                <p style={{ fontSize: 12, color: "#334155", margin: 0, lineHeight: 1.4 }}>
                                  {alert.details}
                                </p>

                                {alert.documentTitle && (
                                  <p style={{ fontSize: 11, color: "#64748b", margin: 0, fontStyle: "italic" }}>
                                    Tài liệu: {alert.documentTitle}
                                  </p>
                                )}

                                <div style={{ display: "flex", justifyContent: "flex-end", marginTop: 2 }}>
                                  <button
                                    type="button"
                                    onClick={() => {
                                      setNotifOpen(false);
                                      router.push(alert.suggestionUrl || `/canh-bao-sai-lech?alertId=${alert.alertId}`);
                                    }}
                                    className="ld-btn ld-btn-primary ld-btn-sm"
                                    style={{
                                      fontSize: 11,
                                      padding: "4px 8px",
                                      background: "#087f5b",
                                      color: "#ffffff",
                                      display: "flex",
                                      alignItems: "center",
                                      gap: 4,
                                    }}
                                  >
                                    <Sparkles size={11} />
                                    <span>Gợi ý sửa tài liệu</span>
                                  </button>
                                </div>
                              </div>
                            );
                          })}
                        </div>
                      )}
                    </>
                  )}
                </div>

                <div
                  style={{
                    padding: "8px 14px",
                    borderTop: "1px solid #f1f5f9",
                    background: "#f8fafc",
                    textAlign: "center",
                  }}
                >
                  <Link
                    href="/canh-bao-sai-lech"
                    onClick={() => setNotifOpen(false)}
                    style={{
                      fontSize: 12,
                      fontWeight: 600,
                      color: "#087f5b",
                      textDecoration: "none",
                      display: "inline-flex",
                      alignItems: "center",
                      gap: 4,
                    }}
                  >
                    <span>Xem tất cả cảnh báo sai lệch</span>
                    <ChevronRight size={13} />
                  </Link>
                </div>
              </div>
            )}
          </div>

          {/* User profile / Login button */}
          {ready && (
            <div style={{ position: "relative" }}>
              {signedIn ? (
                <>
                  <button
                    type="button"
                    onClick={() => { setShowDetailModal(true); setNotifOpen(false); }}
                    style={{
                      display: "flex",
                      alignItems: "center",
                      gap: 8,
                      padding: "4px 8px 4px 4px",
                      borderRadius: 20,
                      background: "#ffffff",
                      border: "1px solid #cbd5e1",
                      boxShadow: "0 1px 2px rgba(0,0,0,0.03)",
                      cursor: "pointer",
                    }}
                  >
                    {user?.avatarUrl ? (
                      <img
                        src={user.avatarUrl}
                        alt="Avatar"
                        referrerPolicy="no-referrer"
                        style={{
                          width: 28,
                          height: 28,
                          borderRadius: "50%",
                          objectFit: "cover",
                        }}
                      />
                    ) : (
                      <div
                        style={{
                          width: 28,
                          height: 28,
                          borderRadius: "50%",
                          background: "#087f5b",
                          display: "grid",
                          placeItems: "center",
                          fontSize: 11,
                          fontWeight: 700,
                          color: "#ffffff",
                        }}
                      >
                        {initials}
                      </div>
                    )}
                    <span className="text-[13px] font-semibold text-[#0f172a] hidden sm:inline">
                      {user?.fullName?.split(" ").slice(-1)[0] || "Tài khoản"}
                    </span>
                    <ChevronDown size={14} className="text-[#64748b]" />
                  </button>


                </>
              ) : (
                <Link
                  href="/login"
                  className="ld-btn ld-btn-primary ld-btn-sm"
                  style={{ borderRadius: 6, fontWeight: 600 }}
                >
                  <User size={14} />
                  Đăng nhập
                </Link>
              )}
            </div>
          )}
        </header>

        {/* Page content */}
        <main
          className={pathname === "/workspace" || pathname?.startsWith("/tai-lieu-cua-toi/editor") ? "" : "ld-app-content"}
          style={{
            flex: 1,
            overflowY: pathname === "/workspace" ? "hidden" : "auto",
            overflowX: pathname === "/workspace" ? "hidden" : undefined,
            padding: pathname === "/workspace" || pathname?.startsWith("/tai-lieu-cua-toi/editor") ? 0 : undefined,
            display: pathname === "/workspace" ? "flex" : undefined,
            flexDirection: pathname === "/workspace" ? "column" : undefined,
            height: pathname === "/workspace" ? "calc(100% - 56px)" : undefined,
            minHeight: 0,
          }}
          onClick={() => { setNotifOpen(false); }}
        >
          {isUnassignedNonAdmin && (
            <div
              style={{
                display: "flex",
                alignItems: "center",
                gap: 8,
                padding: "9px 16px",
                background: "#fffbeb",
                borderBottom: "1px solid #fde68a",
                color: "#92400e",
                fontSize: 12.5,
                fontWeight: 500,
              }}
            >
              <Building2 size={15} style={{ flexShrink: 0, color: "#d97706" }} />
              <span>
                Tài khoản của bạn chưa được gán vào nhóm nào. Vui lòng liên hệ Quản trị viên để truy cập dữ liệu nhóm.
              </span>
            </div>
          )}
          {showGlobalGithubTokenBanner && groupGithubConn && (
            <div
              style={{
                display: "flex",
                alignItems: "center",
                justifyContent: "space-between",
                flexWrap: "wrap",
                gap: 10,
                padding: "9px 16px",
                background: "#fffbeb",
                borderBottom: "1px solid #fde68a",
                color: "#78350f",
                fontSize: 12.5,
              }}
            >
              <div style={{ display: "flex", alignItems: "center", gap: 8, minWidth: 0 }}>
                <AlertTriangle size={15} style={{ flexShrink: 0, color: "#d97706" }} />
                <span>
                  {isGroupConnOwner || canManageGroupGithub
                    ? `Phiên GitHub của nhóm (@${groupGithubConn.githubUsername}) đã hết hạn hoặc bị thu hồi. Bạn có muốn gia hạn phiên làm việc để lấy token mới không?`
                    : `Kết nối GitHub của nhóm (@${groupGithubConn.githubUsername}) hiện đang ở trạng thái Không có token. Bạn vẫn có thể xem các dữ liệu đã lưu bình thường.`}
                </span>
              </div>
              <div style={{ display: "flex", alignItems: "center", gap: 8, flexShrink: 0 }}>
                {(isGroupConnOwner || canManageGroupGithub) ? (
                  <>
                    <button
                      type="button"
                      onClick={() => startGithubOAuthLink(false)}
                      style={{
                        padding: "4px 10px",
                        borderRadius: 6,
                        border: "1px solid #087f5b",
                        background: "#087f5b",
                        color: "#ffffff",
                        fontSize: 12,
                        fontWeight: 600,
                        cursor: "pointer",
                      }}
                    >
                      Có, gia hạn ngay
                    </button>
                    {canManageGroupGithub && (
                      <button
                        type="button"
                        onClick={() => {
                          setShowPatInputInModal(true);
                          setConfirmUnlinkGroup(false);
                          setGithubModalMsg(null);
                          setShowGitHubModal(true);
                        }}
                        style={{
                          padding: "4px 10px",
                          borderRadius: 6,
                          border: "1px solid #d97706",
                          background: "#ffffff",
                          color: "#92400e",
                          fontSize: 12,
                          fontWeight: 600,
                          cursor: "pointer",
                        }}
                      >
                        Nhập PAT vĩnh viễn
                      </button>
                    )}
                    <button
                      type="button"
                      onClick={handleDismissGlobalTokenAlert}
                      style={{
                        padding: "4px 10px",
                        borderRadius: 6,
                        border: "1px solid #e2e8f0",
                        background: "#ffffff",
                        color: "#475569",
                        fontSize: 12,
                        fontWeight: 500,
                        cursor: "pointer",
                      }}
                    >
                      Từ chối
                    </button>
                  </>
                ) : (
                  <button
                    type="button"
                    onClick={handleDismissGlobalTokenAlert}
                    style={{
                      padding: "4px 10px",
                      borderRadius: 6,
                      border: "1px solid #e2e8f0",
                      background: "#ffffff",
                      color: "#475569",
                      fontSize: 12,
                      fontWeight: 500,
                      cursor: "pointer",
                    }}
                  >
                    Đã hiểu
                  </button>
                )}
              </div>
            </div>
          )}
          {children}
        </main>
      </div>

      {/* ═══ MODAL CẢNH BÁO HẾT PHIÊN & GIA HẠN QUYỀN ═══ */}
      {showSessionModal && (
        <div
          style={{
            position: "fixed",
            inset: 0,
            background: "rgba(15, 23, 42, 0.65)",
            backdropFilter: "blur(4px)",
            zIndex: 9999,
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            padding: 16,
          }}
        >
          <div
            className="ld-card"
            style={{
              maxWidth: 440,
              width: "100%",
              padding: 24,
              borderRadius: 16,
              boxShadow: "0 25px 50px -12px rgba(0, 0, 0, 0.25)",
              border: "1px solid #bbf7d0",
              background: "#ffffff",
              animation: "fadeIn 0.2s ease-out",
            }}
          >
            <div style={{ display: "flex", alignItems: "center", gap: 12, marginBottom: 14 }}>
              <div
                style={{
                  width: 44,
                  height: 44,
                  borderRadius: 12,
                  background: "#fef3c7",
                  color: "#d97706",
                  display: "flex",
                  alignItems: "center",
                  justifyContent: "center",
                  flexShrink: 0,
                }}
              >
                <ShieldAlert size={24} />
              </div>
              <div>
                <h3 style={{ fontSize: 17, fontWeight: 700, color: "#0f172a", margin: 0 }}>
                  Phiên làm việc đã hết hạn
                </h3>
                <p style={{ fontSize: 12, color: "#64748b", margin: "2px 0 0" }}>
                  Bảo mật tài khoản LivingDocs
                </p>
              </div>
            </div>

            <p style={{ fontSize: 14, color: "#334155", lineHeight: 1.6, marginBottom: 20 }}>
              Phiên đăng nhập của bạn vừa hết hiệu lực bảo mật. Bạn có muốn <strong>kéo dài phiên làm việc và cấp thêm quyền</strong> để tiếp tục thao tác mà không bị mất dữ liệu không?
            </p>

            {extendError && (
              <div
                style={{
                  padding: "10px 14px",
                  borderRadius: 8,
                  background: "#fef2f2",
                  color: "#b91c1c",
                  fontSize: 12,
                  marginBottom: 16,
                }}
              >
                {extendError}
              </div>
            )}

            <div style={{ display: "flex", gap: 10, justifyContent: "flex-end" }}>
              <button
                type="button"
                onClick={handleLogout}
                className="ld-btn ld-btn-secondary"
                style={{ fontSize: 13, padding: "8px 16px" }}
              >
                <LogOut size={14} />
                Đăng xuất
              </button>
              <button
                type="button"
                onClick={handleExtendSession}
                disabled={extendingSession}
                className="ld-btn ld-btn-primary"
                style={{ fontSize: 13, padding: "8px 18px", gap: 6 }}
              >
                {extendingSession ? (
                  <>
                    <RefreshCw size={14} className="animate-spin" />
                    Đang gia hạn...
                  </>
                ) : (
                  <>
                    <KeyRound size={14} />
                    Gia hạn phiên & Cấp quyền
                  </>
                )}
              </button>
            </div>
          </div>
        </div>
      )}


      {/* ═══ MODAL XEM CHI TIẾT HỒ SƠ NGƯỜI DÙNG (CARD HIỆN ĐẠI) ═══ */}
      {showDetailModal && (
        <div
          style={{
            position: "fixed",
            inset: 0,
            background: "rgba(15, 23, 42, 0.7)",
            backdropFilter: "blur(6px)",
            zIndex: 9999,
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            padding: 16,
          }}
          onClick={() => setShowDetailModal(false)}
        >
          <div
            className="ld-card"
            style={{
              maxWidth: 460,
              width: "100%",
              borderRadius: 20,
              overflow: "hidden",
              boxShadow: "0 25px 50px -12px rgba(0, 0, 0, 0.35)",
              border: "1px solid #e2e8f0",
              background: "#ffffff",
              animation: "fadeIn 0.25s cubic-bezier(0.16, 1, 0.3, 1)",
            }}
            onClick={(e) => e.stopPropagation()}
          >
            {/* Banner Header with Project LivingDocs Cover - Căn giữa 100% rõ nét */}
            <div
              style={{
                position: "relative",
                backgroundColor: "#ffffff",
                padding: "24px 20px 14px",
                display: "flex",
                flexDirection: "column",
                alignItems: "center",
                borderBottom: "1px solid #f1f5f9",
              }}
            >
              <button
                type="button"
                onClick={() => setShowDetailModal(false)}
                className="ld-btn ld-btn-ghost transition-all hover:scale-105"
                style={{
                  position: "absolute",
                  top: 14,
                  right: 14,
                  width: 32,
                  height: 32,
                  borderRadius: "50%",
                  padding: 0,
                  display: "grid",
                  placeItems: "center",
                  background: "rgba(15, 23, 42, 0.08)",
                  color: "#334155",
                }}
              >
                <X size={16} />
              </button>

              {/* Logo & Tên dự án LivingDocs trọn vẹn, không bị che khuất */}
              <img
                src={bannerUrl || "/project-cover.png"}
                alt="LivingDocs Project"
                style={{
                  width: "100%",
                  maxWidth: 260,
                  height: "auto",
                  maxHeight: 140,
                  objectFit: "contain",
                  display: "block",
                  margin: "0 auto",
                }}
              />
            </div>

            {/* Profile Avatar & Primary Info */}
            <div style={{ padding: "18px 24px 24px", position: "relative" }}>
              <div
                style={{
                  display: "flex",
                  justifyContent: "space-between",
                  alignItems: "center",
                  marginBottom: 16,
                }}
              >
                <div
                  style={{
                    width: 76,
                    height: 76,
                    borderRadius: "50%",
                    border: "3px solid #10b981",
                    boxShadow: "0 4px 12px rgba(16, 185, 129, 0.2)",
                    overflow: "hidden",
                    background: "#ecfdf5",
                    display: "grid",
                    placeItems: "center",
                    flexShrink: 0,
                  }}
                >
                  {user?.avatarUrl ? (
                    <img
                      src={user.avatarUrl}
                      alt={user.fullName || "Avatar"}
                      referrerPolicy="no-referrer"
                      style={{ width: "100%", height: "100%", objectFit: "cover" }}
                    />
                  ) : (
                    <span style={{ fontSize: 26, fontWeight: 800, color: "#087f5b" }}>
                      {initials}
                    </span>
                  )}
                </div>

                <div style={{ display: "flex", gap: 8 }}>
                  <button
                    type="button"
                    onClick={() => {
                      setShowDetailModal(false);
                      openProfileModal();
                    }}
                    className="ld-btn ld-btn-primary"
                    style={{
                      fontSize: 12,
                      padding: "7px 16px",
                      borderRadius: 10,
                      gap: 6,
                    }}
                  >
                    <UserCog size={13} />
                    Chỉnh sửa
                  </button>
                </div>
              </div>

              {/* Name & Badge Role */}
              <div style={{ marginBottom: 18 }}>
                <h3
                  style={{
                    fontSize: 20,
                    fontWeight: 800,
                    color: "#0f172a",
                    margin: 0,
                    lineHeight: 1.2,
                  }}
                >
                  {user?.fullName || "Người dùng"}
                </h3>
                <div style={{ display: "flex", alignItems: "center", gap: 8, marginTop: 6, flexWrap: "wrap" }}>
                  <span
                    style={{
                      display: "inline-flex",
                      alignItems: "center",
                      gap: 4,
                      padding: "3px 10px",
                      borderRadius: 9999,
                      background: "#ecfdf5",
                      border: "1px solid #a7f3d0",
                      color: "#047857",
                      fontSize: 11,
                      fontWeight: 700,
                      letterSpacing: "0.02em",
                    }}
                  >
                    <ShieldCheck size={13} />
                    {roles[0]?.replace("ROLE_", "") || "DEVELOPER"}
                  </span>
                  <span
                    style={{
                      display: "inline-flex",
                      alignItems: "center",
                      gap: 4,
                      padding: "3px 8px",
                      borderRadius: 9999,
                      background: "#ffffff",
                      border: "1px solid #cbd5e1",
                      boxShadow: "0 1px 2px rgba(0,0,0,0.03)",
                      color: "#475569",
                      fontSize: 11,
                      fontWeight: 600,
                    }}
                  >
                    <CheckCircle size={12} className="text-[#10b981]" />
                    {user?.status || "ACTIVE"}
                  </span>
                </div>
              </div>

              {/* Bio if exists */}
              {(user?.bio || (typeof window !== "undefined" && localStorage.getItem("ld_user_bio_" + (user?.userId || "me")))) && (
                <div
                  style={{
                    padding: "10px 14px",
                    borderRadius: 10,
                    background: "#f8fafc",
                    border: "1px solid #e2e8f0",
                    fontSize: 12,
                    color: "#475569",
                    lineHeight: 1.5,
                    marginBottom: 16,
                    fontStyle: "italic",
                  }}
                >
                  &ldquo;{user?.bio || (typeof window !== "undefined" ? localStorage.getItem("ld_user_bio_" + (user?.userId || "me")) : "")}&rdquo;
                </div>
              )}

              {/* Detailed Info Grid */}
              <div
                style={{
                  display: "grid",
                  gridTemplateColumns: "1fr",
                  gap: 10,
                  padding: 14,
                  borderRadius: 12,
                  background: "#f8fafc",
                  border: "1px solid #e2e8f0",
                }}
              >
                {/* Enterprise */}
                <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
                  <div
                    style={{
                      width: 32,
                      height: 32,
                      borderRadius: 8,
                      background: "#ecfdf5",
                      color: "#059669",
                      display: "grid",
                      placeItems: "center",
                      flexShrink: 0,
                    }}
                  >
                    <Building2 size={15} />
                  </div>
                  <div style={{ minWidth: 0, flex: 1 }}>
                    <span style={{ fontSize: 11, color: "#64748b", fontWeight: 500, display: "block" }}>
                      Nhóm
                    </span>
                    <span style={{ fontSize: 13, color: "#0f172a", fontWeight: 600 }}>
                      {user?.enterpriseName || (isAdmin ? "Quản trị toàn hệ thống" : "Chưa phân nhóm")}
                    </span>
                  </div>
                </div>

                {/* Email */}
                <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
                  <div
                    style={{
                      width: 32,
                      height: 32,
                      borderRadius: 8,
                      background: "#e0f2fe",
                      color: "#0284c7",
                      display: "grid",
                      placeItems: "center",
                      flexShrink: 0,
                    }}
                  >
                    <Mail size={15} />
                  </div>
                  <div style={{ minWidth: 0, flex: 1 }}>
                    <span style={{ fontSize: 11, color: "#64748b", fontWeight: 500, display: "block" }}>
                      Địa chỉ Email
                    </span>
                    <span
                      style={{
                        fontSize: 13,
                        color: "#0f172a",
                        fontWeight: 600,
                        overflow: "hidden",
                        textOverflow: "ellipsis",
                        display: "block",
                      }}
                    >
                      {user?.email || "Chưa cập nhật"}
                    </span>
                  </div>
                </div>

                {/* Date of Birth */}
                <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
                  <div
                    style={{
                      width: 32,
                      height: 32,
                      borderRadius: 8,
                      background: "#fef3c7",
                      color: "#d97706",
                      display: "grid",
                      placeItems: "center",
                      flexShrink: 0,
                    }}
                  >
                    <Calendar size={15} />
                  </div>
                  <div style={{ minWidth: 0, flex: 1 }}>
                    <span style={{ fontSize: 11, color: "#64748b", fontWeight: 500, display: "block" }}>
                      Ngày tháng năm sinh
                    </span>
                    <span style={{ fontSize: 13, color: "#0f172a", fontWeight: 600 }}>
                      {formatDob(
                        user?.dateOfBirth ||
                        (typeof window !== "undefined"
                          ? localStorage.getItem("ld_user_dob_" + (user?.userId || "me"))
                          : null)
                      )}
                    </span>
                  </div>
                </div>

                {/* GitHub */}
                <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 10 }}>
                  <div style={{ display: "flex", alignItems: "center", gap: 10, minWidth: 0 }}>
                    <div
                      style={{
                        width: 32,
                        height: 32,
                        borderRadius: 8,
                        background: "#f1f5f9",
                        color: "#334155",
                        display: "grid",
                        placeItems: "center",
                        flexShrink: 0,
                      }}
                    >
                      <svg className="w-4 h-4 fill-current" viewBox="0 0 24 24">
                        <path d="M12 0C5.37 0 0 5.37 0 12c0 5.31 3.435 9.795 8.205 11.385.6.105.825-.255.825-.57 0-.285-.015-1.23-.015-2.235-3.015.555-3.795-.735-4.035-1.41-.135-.345-.72-1.41-1.23-1.695-.42-.225-1.02-.78-.015-.795.945-.015 1.62.87 1.845 1.23 1.08 1.815 2.805 1.305 3.495.99.105-.78.42-1.305.765-1.605-2.67-.3-5.46-1.335-5.46-5.925 0-1.305.465-2.385 1.23-3.225-.12-.3-.54-1.53.12-3.18 0 0 1.005-.315 3.3 1.23.96-.27 1.98-.405 3-.405s2.04.135 3 .405c2.295-1.56 3.3-1.23 3.3-1.23.66 1.65.24 2.88.12 3.18.765.84 1.23 1.905 1.23 3.225 0 4.605-2.805 5.625-5.475 5.925.435.375.81 1.095.81 2.22 0 1.605-.015 2.895-.015 3.3 0 .315.225.69.825.57A12.02 12.02 0 0024 12c0-6.63-5.37-12-12-12z" />
                      </svg>
                    </div>
                    <div style={{ minWidth: 0 }}>
                      <span style={{ fontSize: 11, color: "#64748b", fontWeight: 500, display: "block" }}>
                        GitHub của nhóm
                      </span>
                      <span style={{ fontSize: 13, color: "#0f172a", fontWeight: 600 }}>
                        {groupGithubConn?.githubUsername
                          ? `@${groupGithubConn.githubUsername}`
                          : user?.githubUsername
                          ? `@${user.githubUsername}`
                          : "Chưa liên kết"}
                      </span>
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={() => {
                      setGithubModalMsg(null);
                      setConfirmUnlinkGroup(false);
                      setShowGitHubModal(true);
                    }}
                    className="inline-flex items-center gap-1.5 rounded-[6px] border border-emerald-600 bg-emerald-50 px-2.5 py-1 text-xs font-semibold text-emerald-700 transition hover:bg-emerald-100"
                    title="Xem hoặc quản lý liên kết GitHub của nhóm"
                  >
                    {groupGithubConn?.githubUsername
                      ? canManageGroupGithub
                        ? "Quản lý"
                        : "Chi tiết"
                      : "Liên kết ngay"}
                  </button>
                </div>

                {/* User ID / Created Date */}
                <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
                  <div
                    style={{
                      width: 32,
                      height: 32,
                      borderRadius: 8,
                      background: "#f3e8ff",
                      color: "#9333ea",
                      display: "grid",
                      placeItems: "center",
                      flexShrink: 0,
                    }}
                  >
                    <Clock size={15} />
                  </div>
                  <div style={{ minWidth: 0, flex: 1 }}>
                    <span style={{ fontSize: 11, color: "#64748b", fontWeight: 500, display: "block" }}>
                      Tham gia hệ thống
                    </span>
                    <span style={{ fontSize: 13, color: "#0f172a", fontWeight: 600 }}>
                      {user?.createdAt
                        ? new Date(user.createdAt).toLocaleDateString("vi-VN")
                        : "Chưa có"}
                    </span>
                  </div>
                </div>
              </div>

              {/* Action Buttons: Đăng xuất, Chuyển đổi tài khoản & Đóng */}
              <div style={{ marginTop: 16, display: "flex", flexDirection: "column", gap: 10 }}>
                <button
                  type="button"
                  onClick={openSwitchAccountModal}
                  className="ld-btn w-full"
                  style={{
                    fontSize: 13,
                    padding: "9px 16px",
                    borderRadius: 10,
                    justifyContent: "center",
                    gap: 8,
                    background: "#ecfdf5",
                    color: "#047857",
                    border: "1px solid #a7f3d0",
                    fontWeight: 700,
                  }}
                >
                  <RefreshCw size={14} />
                  Chuyển đổi tài khoản
                </button>

                <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 10 }}>
                  <button
                    type="button"
                    onClick={() => {
                      setShowDetailModal(false);
                      handleLogout();
                    }}
                    className="ld-btn ld-btn-danger w-full"
                    style={{
                      fontSize: 13,
                      padding: "8px 16px",
                      borderRadius: 10,
                      justifyContent: "center",
                      gap: 6,
                    }}
                  >
                    <LogOut size={14} />
                    Đăng xuất
                  </button>

                  <button
                    type="button"
                    onClick={() => setShowDetailModal(false)}
                    className="ld-btn ld-btn-secondary w-full"
                    style={{
                      fontSize: 13,
                      padding: "8px 16px",
                      borderRadius: 10,
                      justifyContent: "center",
                    }}
                  >
                    Đóng
                  </button>
                </div>
              </div>
            </div>
          </div>
        </div>
      )}

      {/* ═══ MODAL ĐỔI THÔNG TIN CÁ NHÂN & MẬT KHẨU ═══ */}
      {showProfileModal && (
        <div
          style={{
            position: "fixed",
            inset: 0,
            background: "rgba(15, 23, 42, 0.65)",
            backdropFilter: "blur(4px)",
            zIndex: 9999,
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            padding: 16,
          }}
        >
          <div
            className="ld-card"
            style={{
              maxWidth: 480,
              width: "100%",
              padding: 24,
              borderRadius: 16,
              boxShadow: "0 25px 50px -12px rgba(0, 0, 0, 0.25)",
              border: "1px solid #e2e8f0",
              background: "#ffffff",
              animation: "fadeIn 0.2s ease-out",
            }}
          >
            <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", marginBottom: 16 }}>
              <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
                <div
                  style={{
                    width: 38,
                    height: 38,
                    borderRadius: 10,
                    background: "#ecfdf5",
                    color: "#059669",
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "center",
                  }}
                >
                  <UserCog size={20} />
                </div>
                <div>
                  <h3 style={{ fontSize: 16, fontWeight: 700, color: "#0f172a", margin: 0 }}>
                    Cập nhật tài khoản
                  </h3>
                  <p style={{ fontSize: 12, color: "#64748b", margin: "2px 0 0" }}>
                    Thay đổi tên, ảnh đại diện và mật khẩu cá nhân
                  </p>
                </div>
              </div>
              <button
                type="button"
                onClick={() => setShowProfileModal(false)}
                className="ld-btn ld-btn-ghost"
                style={{ padding: 4 }}
              >
                <X size={18} />
              </button>
            </div>

            {profileSuccessMsg && (
              <div
                style={{
                  padding: "10px 14px",
                  borderRadius: 8,
                  background: "#f0fdf4",
                  color: "#166534",
                  border: "1px solid #bbf7d0",
                  fontSize: 13,
                  marginBottom: 14,
                  display: "flex",
                  alignItems: "center",
                  gap: 8,
                }}
              >
                <Check size={16} />
                {profileSuccessMsg}
              </div>
            )}

            {profileErrorMsg && (
              <div
                style={{
                  padding: "10px 14px",
                  borderRadius: 8,
                  background: "#fef2f2",
                  color: "#b91c1c",
                  border: "1px solid #fecaca",
                  fontSize: 13,
                  marginBottom: 14,
                }}
              >
                {profileErrorMsg}
              </div>
            )}

            <form onSubmit={handleSaveProfile} style={{ display: "flex", flexDirection: "column", gap: 14 }}>
              <div>
                <label style={{ display: "block", fontSize: 12, fontWeight: 600, color: "#334155", marginBottom: 4 }}>
                  Họ và tên
                </label>
                <input
                  type="text"
                  value={profileFullName}
                  onChange={(e) => setProfileFullName(e.target.value)}
                  placeholder="Nhập họ và tên của bạn"
                  className="ld-input w-full"
                  required
                />
              </div>

              <div>
                <label style={{ display: "block", fontSize: 12, fontWeight: 600, color: "#334155", marginBottom: 4 }}>
                  URL Ảnh đại diện
                </label>
                <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
                  <div
                    style={{
                      width: 42,
                      height: 42,
                      borderRadius: "50%",
                      backgroundColor: "#f1f5f9",
                      border: "1.5px solid #cbd5e1",
                      overflow: "hidden",
                      display: "flex",
                      alignItems: "center",
                      justifyContent: "center",
                      flexShrink: 0,
                    }}
                  >
                    {profileAvatarUrl ? (
                      <img
                        src={profileAvatarUrl}
                        alt="Preview"
                        referrerPolicy="no-referrer"
                        style={{ width: "100%", height: "100%", objectFit: "cover" }}
                        onLoad={(e) => {
                          (e.target as HTMLImageElement).style.display = "block";
                        }}
                        onError={(e) => {
                          (e.target as HTMLImageElement).style.display = "none";
                        }}
                      />
                    ) : (
                      <span style={{ fontSize: 16, fontWeight: 700, color: "#94a3b8" }}>
                        {(profileFullName || "U").charAt(0).toUpperCase()}
                      </span>
                    )}
                  </div>
                  <div style={{ flex: 1 }}>
                    <input
                      type="url"
                      value={profileAvatarUrl}
                      onChange={(e) => setProfileAvatarUrl(cleanAvatarUrl(e.target.value))}
                      placeholder="https://example.com/avatar.png"
                      className="ld-input w-full"
                    />
                  </div>
                </div>
                <span style={{ fontSize: 11, color: "#64748b", marginTop: 4, display: "block" }}>
                  💡 Dán link ảnh trực tiếp (.png, .jpg, .webp). Tự động trích xuất nếu bạn dán link Google Hình ảnh.
                </span>
              </div>

              <div>
                <label style={{ display: "block", fontSize: 12, fontWeight: 600, color: "#334155", marginBottom: 4 }}>
                  Ngày tháng năm sinh
                </label>
                <input
                  type="date"
                  value={profileDob}
                  onChange={(e) => setProfileDob(e.target.value)}
                  className="ld-input w-full"
                />
              </div>

              <div>
                <label style={{ display: "block", fontSize: 12, fontWeight: 600, color: "#334155", marginBottom: 4 }}>
                  Tiểu sử ngắn / Giới thiệu
                </label>
                <textarea
                  value={profileBio}
                  onChange={(e) => setProfileBio(e.target.value)}
                  placeholder="Giới thiệu đôi nét về bản thân..."
                  className="ld-input w-full resize-none"
                  rows={2}
                />
              </div>

              <div style={{ borderTop: "1px dashed #e2e8f0", paddingTop: 12, marginTop: 4 }}>
                <span style={{ fontSize: 12, fontWeight: 700, color: "#0f172a", display: "block", marginBottom: 6 }}>
                  Liên kết tài khoản GitHub
                </span>
                <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", padding: "10px 12px", background: "#f8fafc", border: "1px solid #e2e8f0", borderRadius: 8 }}>
                  <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
                    <svg className="w-5 h-5 text-slate-700 fill-current shrink-0" viewBox="0 0 24 24">
                      <path d="M12 0C5.37 0 0 5.37 0 12c0 5.31 3.435 9.795 8.205 11.385.6.105.825-.255.825-.57 0-.285-.015-1.23-.015-2.235-3.015.555-3.795-.735-4.035-1.41-.135-.345-.72-1.41-1.23-1.695-.42-.225-1.02-.78-.015-.795.945-.015 1.62.87 1.845 1.23 1.08 1.815 2.805 1.305 3.495.99.105-.78.42-1.305.765-1.605-2.67-.3-5.46-1.335-5.46-5.925 0-1.305.465-2.385 1.23-3.225-.12-.3-.54-1.53.12-3.18 0 0 1.005-.315 3.3 1.23.96-.27 1.98-.405 3-.405s2.04.135 3 .405c2.295-1.56 3.3-1.23 3.3-1.23.66 1.65.24 2.88.12 3.18.765.84 1.23 1.905 1.23 3.225 0 4.605-2.805 5.625-5.475 5.925.435.375.81 1.095.81 2.22 0 1.605-.015 2.895-.015 3.3 0 .315.225.69.825.57A12.02 12.02 0 0024 12c0-6.63-5.37-12-12-12z" />
                    </svg>
                    <div>
                      <p style={{ fontSize: 13, fontWeight: 600, color: "#0f172a", margin: 0 }}>
                        {groupGithubConn?.githubUsername
                          ? `@${groupGithubConn.githubUsername}`
                          : "Nhóm chưa liên kết GitHub"}
                      </p>
                      <p style={{ fontSize: 11, color: "#64748b", margin: 0 }}>
                        {groupGithubConn?.githubUsername
                          ? groupGithubConn.valid
                            ? "GitHub dùng chung của nhóm đang kết nối"
                            : "Đang ở trạng thái Không có token"
                          : "Liên kết GitHub cho nhóm để đồng bộ kho lưu trữ"}
                      </p>
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={() => {
                      setGithubModalMsg(null);
                      setConfirmUnlinkGroup(false);
                      setShowGitHubModal(true);
                    }}
                    className="inline-flex items-center gap-1 rounded-[6px] bg-slate-900 px-3 py-1.5 text-xs font-semibold text-white transition hover:bg-slate-800"
                  >
                    {groupGithubConn?.githubUsername
                      ? canManageGroupGithub
                        ? "Quản lý GitHub"
                        : "Xem liên kết"
                      : "Liên kết GitHub"}
                  </button>
                </div>
              </div>

              <div style={{ borderTop: "1px dashed #e2e8f0", paddingTop: 12, marginTop: 4 }}>
                <span style={{ fontSize: 12, fontWeight: 700, color: "#0f172a", display: "block", marginBottom: 8 }}>
                  Đổi mật khẩu (Bỏ trống nếu không muốn đổi)
                </span>

                <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
                  <div>
                    <label style={{ display: "block", fontSize: 12, fontWeight: 500, color: "#475569", marginBottom: 4 }}>
                      Mật khẩu hiện tại
                    </label>
                    <div style={{ position: "relative" }}>
                      <input
                        type={showOldPassword ? "text" : "password"}
                        value={profileOldPassword}
                        onChange={(e) => setProfileOldPassword(e.target.value)}
                        placeholder="Nhập mật khẩu đang dùng"
                        className="ld-input w-full"
                        style={{ paddingRight: 38 }}
                      />
                      <button
                        type="button"
                        onClick={() => setShowOldPassword((v) => !v)}
                        title={showOldPassword ? "Ẩn mật khẩu" : "Hiện mật khẩu"}
                        style={{
                          position: "absolute",
                          right: 10,
                          top: "50%",
                          transform: "translateY(-50%)",
                          border: "none",
                          background: "transparent",
                          color: "#64748b",
                          cursor: "pointer",
                          padding: 2,
                          display: "grid",
                          placeItems: "center",
                        }}
                      >
                        {showOldPassword ? <EyeOff size={16} /> : <Eye size={16} />}
                      </button>
                    </div>
                  </div>
                  <div>
                    <label style={{ display: "block", fontSize: 12, fontWeight: 500, color: "#475569", marginBottom: 4 }}>
                      Mật khẩu mới (tối thiểu 6 ký tự)
                    </label>
                    <div style={{ position: "relative" }}>
                      <input
                        type={showNewPassword ? "text" : "password"}
                        value={profileNewPassword}
                        onChange={(e) => setProfileNewPassword(e.target.value)}
                        placeholder="Nhập mật khẩu mới"
                        className="ld-input w-full"
                        style={{ paddingRight: 38 }}
                      />
                      <button
                        type="button"
                        onClick={() => setShowNewPassword((v) => !v)}
                        title={showNewPassword ? "Ẩn mật khẩu" : "Hiện mật khẩu"}
                        style={{
                          position: "absolute",
                          right: 10,
                          top: "50%",
                          transform: "translateY(-50%)",
                          border: "none",
                          background: "transparent",
                          color: "#64748b",
                          cursor: "pointer",
                          padding: 2,
                          display: "grid",
                          placeItems: "center",
                        }}
                      >
                        {showNewPassword ? <EyeOff size={16} /> : <Eye size={16} />}
                      </button>
                    </div>
                  </div>
                </div>
              </div>

              <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", marginTop: 12, paddingTop: 12, borderTop: "1px solid #e2e8f0" }}>
                <button
                  type="button"
                  onClick={() => {
                    setShowProfileModal(false);
                    handleLogout();
                  }}
                  className="ld-btn ld-btn-ghost text-red-600 hover:bg-red-50"
                  style={{ fontSize: 13, padding: "8px 12px", gap: 6, color: "#ef4444" }}
                >
                  <LogOut size={14} />
                  Đăng xuất
                </button>
                <div style={{ display: "flex", gap: 10 }}>
                  <button
                    type="button"
                    onClick={() => setShowProfileModal(false)}
                    className="ld-btn ld-btn-secondary"
                    style={{ fontSize: 13, padding: "8px 16px" }}
                  >
                    Hủy
                  </button>
                  <button
                    type="submit"
                    disabled={updatingProfile}
                    className="ld-btn ld-btn-primary"
                    style={{ fontSize: 13, padding: "8px 18px", gap: 6 }}
                  >
                    {updatingProfile ? (
                      <>
                        <RefreshCw size={14} className="animate-spin" />
                        Đang lưu...
                      </>
                    ) : (
                      <>
                        <Check size={14} />
                        Lưu thay đổi
                      </>
                    )}
                  </button>
                </div>
              </div>
            </form>
          </div>
        </div>
      )}
      {/* ── MODAL XÁC NHẬN LIÊN KẾT / ĐỔI TÀI KHOẢN GITHUB ── */}
      {showGitHubModal && (
        <div
          style={{
            position: "fixed",
            inset: 0,
            background: "rgba(15, 23, 42, 0.65)",
            backdropFilter: "blur(4px)",
            zIndex: 9999,
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            padding: 16,
          }}
        >
          <div
            className="ld-card"
            style={{
              maxWidth: 480,
              width: "100%",
              padding: 24,
              borderRadius: 16,
              boxShadow: "0 25px 50px -12px rgba(0, 0, 0, 0.25)",
              border: "1px solid #e2e8f0",
              background: "#ffffff",
              position: "relative",
            }}
          >
            <button
              type="button"
              onClick={() => setShowGitHubModal(false)}
              className="ld-btn ld-btn-ghost"
              style={{ position: "absolute", top: 16, right: 16, padding: 4 }}
            >
              <X size={18} />
            </button>

            <div style={{ display: "flex", alignItems: "center", gap: 12, marginBottom: 16 }}>
              <div
                style={{
                  width: 44,
                  height: 44,
                  borderRadius: 12,
                  background: "#0f172a",
                  color: "#ffffff",
                  display: "flex",
                  alignItems: "center",
                  justifyContent: "center",
                  flexShrink: 0,
                }}
              >
                <svg className="w-6 h-6 fill-current" viewBox="0 0 24 24">
                  <path d="M12 0C5.37 0 0 5.37 0 12c0 5.31 3.435 9.795 8.205 11.385.6.105.825-.255.825-.57 0-.285-.015-1.23-.015-2.235-3.015.555-3.795-.735-4.035-1.41-.135-.345-.72-1.41-1.23-1.695-.42-.225-1.02-.78-.015-.795.945-.015 1.62.87 1.845 1.23 1.08 1.815 2.805 1.305 3.495.99.105-.78.42-1.305.765-1.605-2.67-.3-5.46-1.335-5.46-5.925 0-1.305.465-2.385 1.23-3.225-.12-.3-.54-1.53.12-3.18 0 0 1.005-.315 3.3 1.23.96-.27 1.98-.405 3-.405s2.04.135 3 .405c2.295-1.56 3.3-1.23 3.3-1.23.66 1.65.24 2.88.12 3.18.765.84 1.23 1.905 1.23 3.225 0 4.605-2.805 5.625-5.475 5.925.435.375.81 1.095.81 2.22 0 1.605-.015 2.895-.015 3.3 0 .315.225.69.825.57A12.02 12.02 0 0024 12c0-6.63-5.37-12-12-12z" />
                </svg>
              </div>
              <div>
                <h3 style={{ fontSize: 17, fontWeight: 700, color: "#0f172a", margin: 0 }}>
                  {groupGithubConn?.githubUsername
                    ? "Liên kết GitHub của nhóm"
                    : "Liên kết GitHub cho nhóm"}
                </h3>
                <div style={{ display: "flex", alignItems: "center", gap: 6, marginTop: 3, flexWrap: "wrap" }}>
                  <span style={{ fontSize: 12, color: "#64748b" }}>Trạng thái:</span>
                  {groupGithubConn?.githubUsername ? (
                    <>
                      <span style={{ fontSize: 11, fontWeight: 600, color: "#047857", background: "#ecfdf5", padding: "1px 8px", borderRadius: 12, border: "1px solid #a7f3d0" }}>
                        @{groupGithubConn.githubUsername}
                      </span>
                      {!groupGithubConn.valid && (
                        <span style={{ fontSize: 11, fontWeight: 600, color: "#475569", background: "#f1f5f9", padding: "1px 8px", borderRadius: 12, border: "1px solid #cbd5e1" }}>
                          Không có token
                        </span>
                      )}
                    </>
                  ) : (
                    <span style={{ fontSize: 11, fontWeight: 600, color: "#b45309", background: "#fffbeb", padding: "1px 8px", borderRadius: 12, border: "1px solid #fde68a" }}>
                      Chưa liên kết
                    </span>
                  )}
                </div>
              </div>
            </div>

            {githubModalMsg && (
              <div
                style={{
                  padding: "10px 12px",
                  borderRadius: 8,
                  marginBottom: 14,
                  fontSize: 12.5,
                  background: githubModalMsg.ok ? "#ecfdf5" : "#fef2f2",
                  border: `1px solid ${githubModalMsg.ok ? "#a7f3d0" : "#fecaca"}`,
                  color: githubModalMsg.ok ? "#065f46" : "#991b1b",
                }}
              >
                {githubModalMsg.text}
              </div>
            )}

            {groupGithubConn?.githubUsername ? (
              <>
                <div style={{ background: "#f8fafc", border: "1px solid #e2e8f0", borderRadius: 10, padding: 14, marginBottom: 16 }}>
                  <p style={{ fontSize: 13, color: "#334155", margin: 0, lineHeight: 1.5 }}>
                    GitHub đang liên kết của nhóm: <strong>@{groupGithubConn.githubUsername}</strong>. Toàn bộ thành viên trong nhóm dùng chung kết nối này để đồng bộ kho lưu trữ và tài liệu.
                  </p>
                  {!canManageGroupGithub && (
                    <p style={{ fontSize: 12, color: "#64748b", margin: "8px 0 0", lineHeight: 1.5 }}>
                      Chỉ Quản trị viên, Quản lý hoặc Trưởng nhóm kỹ thuật mới có quyền hủy liên kết hoặc đổi sang tài khoản GitHub khác.
                    </p>
                  )}
                </div>

                {canManageGroupGithub && showPatInputInModal && (
                  <form onSubmit={handleSavePatToken} style={{ marginBottom: 16, padding: 12, borderRadius: 10, background: "#f8fafc", border: "1px solid #cbd5e1" }}>
                    <label style={{ display: "block", fontSize: 12, fontWeight: 600, color: "#0f172a", marginBottom: 6 }}>
                      Personal Access Token GitHub không thời hạn
                    </label>
                    <input
                      type="password"
                      value={patTokenInput}
                      onChange={(e) => setPatTokenInput(e.target.value)}
                      placeholder="ghp_... hoặc github_pat_..."
                      style={{
                        width: "100%",
                        padding: "8px 10px",
                        fontSize: 12.5,
                        borderRadius: 6,
                        border: "1px solid #cbd5e1",
                        background: "#ffffff",
                        marginBottom: 8,
                      }}
                    />
                    <div style={{ display: "flex", gap: 8 }}>
                      <button
                        type="submit"
                        disabled={patSubmitting}
                        className="ld-btn ld-btn-primary"
                        style={{ flex: 1, justifyContent: "center", fontSize: 12, padding: "7px 12px" }}
                      >
                        {patSubmitting ? "Đang xác thực..." : "Lưu Token cho nhóm"}
                      </button>
                      <button
                        type="button"
                        onClick={() => {
                          setShowPatInputInModal(false);
                          setPatTokenInput("");
                        }}
                        className="ld-btn ld-btn-ghost"
                        style={{ fontSize: 12, padding: "7px 12px" }}
                      >
                        Đóng
                      </button>
                    </div>
                  </form>
                )}

                {canManageGroupGithub && confirmUnlinkGroup && (
                  <div style={{ marginBottom: 16, padding: 12, borderRadius: 10, background: "#fffbeb", border: "1px solid #fcd34d" }}>
                    <p style={{ fontSize: 12.5, fontWeight: 600, color: "#92400e", margin: "0 0 6px" }}>
                      Xác nhận hủy liên kết GitHub của nhóm
                    </p>
                    <p style={{ fontSize: 12, color: "#78350f", margin: "0 0 10px", lineHeight: 1.5 }}>
                      Cả nhóm sẽ bị ngắt kết nối khỏi @{groupGithubConn.githubUsername} và toàn bộ tài liệu thuộc các kho lưu trữ cũ sẽ bị đóng băng chỉ để xem lịch sử. Bạn có chắc chắn muốn tiếp tục không?
                    </p>
                    <div style={{ display: "flex", gap: 8 }}>
                      <button
                        type="button"
                        disabled={unlinkingGroup}
                        onClick={handleUnlinkGroupGithub}
                        style={{
                          flex: 1,
                          padding: "7px 12px",
                          borderRadius: 6,
                          border: "none",
                          background: "#b45309",
                          color: "#ffffff",
                          fontSize: 12,
                          fontWeight: 600,
                          cursor: "pointer",
                        }}
                      >
                        {unlinkingGroup ? "Đang hủy liên kết..." : "Xác nhận hủy liên kết & Đóng băng tài liệu"}
                      </button>
                      <button
                        type="button"
                        onClick={() => setConfirmUnlinkGroup(false)}
                        className="ld-btn ld-btn-ghost"
                        style={{ fontSize: 12, padding: "7px 12px" }}
                      >
                        Quay lại
                      </button>
                    </div>
                  </div>
                )}

                <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
                  {(isGroupConnOwner || canManageGroupGithub) && (
                    <button
                      type="button"
                      onClick={() => startGithubOAuthLink(false)}
                      className="ld-btn ld-btn-primary w-full"
                      style={{ fontSize: 13, padding: "9px 16px", justifyContent: "center", gap: 8 }}
                    >
                      <RefreshCw size={15} />
                      Gia hạn phiên @{groupGithubConn.githubUsername}
                    </button>
                  )}

                  {canManageGroupGithub && !showPatInputInModal && (
                    <button
                      type="button"
                      onClick={() => setShowPatInputInModal(true)}
                      className="ld-btn ld-btn-secondary w-full"
                      style={{ fontSize: 12.5, padding: "8px 14px", justifyContent: "center", gap: 8 }}
                    >
                      <KeyRound size={14} />
                      Dùng Personal Access Token không thời hạn
                    </button>
                  )}

                  {canManageGroupGithub && !confirmUnlinkGroup && (
                    <button
                      type="button"
                      onClick={() => setConfirmUnlinkGroup(true)}
                      style={{
                        width: "100%",
                        padding: "8px 14px",
                        borderRadius: 8,
                        border: "1px solid #fecaca",
                        background: "#fef2f2",
                        color: "#b91c1c",
                        fontSize: 12.5,
                        fontWeight: 600,
                        cursor: "pointer",
                      }}
                    >
                      Hủy liên kết & Đổi GitHub mới
                    </button>
                  )}

                  <button
                    type="button"
                    onClick={() => setShowGitHubModal(false)}
                    className="ld-btn ld-btn-ghost w-full"
                    style={{ fontSize: 12, padding: "6px 12px", justifyContent: "center", color: "#64748b" }}
                  >
                    Đóng
                  </button>
                </div>
              </>
            ) : (
              <>
                <div style={{ background: "#f8fafc", border: "1px solid #e2e8f0", borderRadius: 10, padding: 14, marginBottom: 16 }}>
                  <p style={{ fontSize: 13, color: "#334155", margin: 0, fontWeight: 600 }}>
                    Liên kết 1 tài khoản GitHub cho toàn nhóm:
                  </p>
                  <ul style={{ margin: "8px 0 0", paddingLeft: 18, fontSize: 12, color: "#475569", lineHeight: 1.6 }}>
                    <li>Tự động nạp danh sách kho lưu trữ của GitHub này vào nhóm</li>
                    <li>Theo dõi Pull Request, Commit và phát hiện lệch tài liệu kỹ thuật</li>
                    <li>Các thành viên trong nhóm dùng chung dữ liệu mà không ghi đè lẫn nhau</li>
                  </ul>
                </div>

                {canManageGroupGithub && showPatInputInModal && (
                  <form onSubmit={handleSavePatToken} style={{ marginBottom: 14, padding: 12, borderRadius: 10, background: "#f8fafc", border: "1px solid #cbd5e1" }}>
                    <label style={{ display: "block", fontSize: 12, fontWeight: 600, color: "#0f172a", marginBottom: 6 }}>
                      Personal Access Token GitHub không thời hạn
                    </label>
                    <input
                      type="password"
                      value={patTokenInput}
                      onChange={(e) => setPatTokenInput(e.target.value)}
                      placeholder="ghp_... hoặc github_pat_..."
                      style={{
                        width: "100%",
                        padding: "8px 10px",
                        fontSize: 12.5,
                        borderRadius: 6,
                        border: "1px solid #cbd5e1",
                        background: "#ffffff",
                        marginBottom: 8,
                      }}
                    />
                    <div style={{ display: "flex", gap: 8 }}>
                      <button
                        type="submit"
                        disabled={patSubmitting}
                        className="ld-btn ld-btn-primary"
                        style={{ flex: 1, justifyContent: "center", fontSize: 12, padding: "7px 12px" }}
                      >
                        {patSubmitting ? "Đang xác thực..." : "Lưu Token cho nhóm"}
                      </button>
                      <button
                        type="button"
                        onClick={() => setShowPatInputInModal(false)}
                        className="ld-btn ld-btn-ghost"
                        style={{ fontSize: 12, padding: "7px 12px" }}
                      >
                        Đóng
                      </button>
                    </div>
                  </form>
                )}

                <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
                  <button
                    type="button"
                    onClick={() => startGithubOAuthLink(true)}
                    className="ld-btn ld-btn-primary w-full"
                    style={{
                      fontSize: 13,
                      padding: "10px 16px",
                      justifyContent: "center",
                      gap: 8,
                      background: "#0f172a",
                      color: "#ffffff",
                    }}
                  >
                    <svg className="w-4 h-4 fill-current" viewBox="0 0 24 24">
                      <path d="M12 0C5.37 0 0 5.37 0 12c0 5.31 3.435 9.795 8.205 11.385.6.105.825-.255.825-.57 0-.285-.015-1.23-.015-2.235-3.015.555-3.795-.735-4.035-1.41-.135-.345-.72-1.41-1.23-1.695-.42-.225-1.02-.78-.015-.795.945-.015 1.62.87 1.845 1.23 1.08 1.815 2.805 1.305 3.495.99.105-.78.42-1.305.765-1.605-2.67-.3-5.46-1.335-5.46-5.925 0-1.305.465-2.385 1.23-3.225-.12-.3-.54-1.53.12-3.18 0 0 1.005-.315 3.3 1.23.96-.27 1.98-.405 3-.405s2.04.135 3 .405c2.295-1.56 3.3-1.23 3.3-1.23.66 1.65.24 2.88.12 3.18.765.84 1.23 1.905 1.23 3.225 0 4.605-2.805 5.625-5.475 5.925.435.375.81 1.095.81 2.22 0 1.605-.015 2.895-.015 3.3 0 .315.225.69.825.57A12.02 12.02 0 0024 12c0-6.63-5.37-12-12-12z" />
                    </svg>
                    Liên kết GitHub cho nhóm ngay
                  </button>

                  {canManageGroupGithub && !showPatInputInModal && (
                    <button
                      type="button"
                      onClick={() => setShowPatInputInModal(true)}
                      className="ld-btn ld-btn-secondary w-full"
                      style={{ fontSize: 12.5, padding: "8px 14px", justifyContent: "center", gap: 8 }}
                    >
                      <KeyRound size={14} />
                      Hoặc nhập Personal Access Token
                    </button>
                  )}

                  <button
                    type="button"
                    onClick={() => setShowGitHubModal(false)}
                    className="ld-btn ld-btn-ghost w-full"
                    style={{ fontSize: 12, padding: "6px 12px", justifyContent: "center", color: "#64748b" }}
                  >
                    Để sau
                  </button>
                </div>
              </>
            )}
          </div>
        </div>
      )}

      {/* ── MODAL CHUYỂN NHANH TÀI KHOẢN KHÁC (KHÔNG CẦN ĐĂNG XUẤT) ── */}
      {showSwitchAccountModal && (
        <div
          style={{
            position: "fixed",
            inset: 0,
            background: "rgba(15, 23, 42, 0.65)",
            backdropFilter: "blur(4px)",
            zIndex: 9999,
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            padding: 16,
          }}
          onClick={() => setShowSwitchAccountModal(false)}
        >
          <div
            className="ld-card"
            style={{
              maxWidth: 460,
              width: "100%",
              padding: 24,
              borderRadius: 16,
              boxShadow: "0 25px 50px -12px rgba(0, 0, 0, 0.25)",
              border: "1px solid #e2e8f0",
              background: "#ffffff",
              position: "relative",
              maxHeight: "90vh",
              overflowY: "auto",
            }}
            onClick={(e) => e.stopPropagation()}
          >
            <button
              type="button"
              onClick={() => setShowSwitchAccountModal(false)}
              className="ld-btn ld-btn-ghost"
              style={{ position: "absolute", top: 16, right: 16, padding: 4 }}
            >
              <X size={18} />
            </button>

            <div style={{ display: "flex", alignItems: "center", gap: 12, marginBottom: 16 }}>
              <div
                style={{
                  width: 42,
                  height: 42,
                  borderRadius: 12,
                  background: "#ecfdf5",
                  color: "#059669",
                  display: "grid",
                  placeItems: "center",
                  flexShrink: 0,
                }}
              >
                <Users size={20} />
              </div>
              <div>
                <h3 style={{ fontSize: 17, fontWeight: 700, color: "#0f172a", margin: 0 }}>
                  Chuyển Đổi Tài Khoản
                </h3>
              </div>
            </div>

            {/* Danh sách tài khoản đã lưu trên trình duyệt */}
            {savedAccounts.length > 0 && (
              <div style={{ marginBottom: 18 }}>
                <span style={{ fontSize: 11, fontWeight: 700, textTransform: "uppercase", color: "#64748b", letterSpacing: "0.04em", display: "block", marginBottom: 8 }}>
                  Tài Khoản đã lưu ({savedAccounts.length})
                </span>
                <div style={{ display: "flex", flexDirection: "column", gap: 8, maxHeight: 210, overflowY: "auto" }}>
                  {savedAccounts.map((entry) => {
                    const isCurrent =
                      entry.user?.userId === user?.userId ||
                      entry.user?.email?.toLowerCase() === user?.email?.toLowerCase();
                    const roleBadge =
                      Array.isArray(entry.user?.roles) && entry.user.roles.length > 0
                        ? String(entry.user.roles[0]).replace("ROLE_", "")
                        : "DEVELOPER";

                    return (
                      <div
                        key={entry.user?.userId || entry.user?.email}
                        onClick={() => {
                          if (!isCurrent) handleQuickSwitch(entry);
                        }}
                        style={{
                          display: "flex",
                          alignItems: "center",
                          justifyContent: "space-between",
                          gap: 10,
                          padding: "10px 12px",
                          borderRadius: 10,
                          border: isCurrent ? "1.5px solid #059669" : "1px solid #e2e8f0",
                          background: isCurrent ? "#f0fdf4" : "#f8fafc",
                          cursor: isCurrent ? "default" : "pointer",
                          transition: "all 0.15s ease",
                        }}
                      >
                        <div style={{ display: "flex", alignItems: "center", gap: 10, minWidth: 0, flex: 1 }}>
                          {entry.user?.avatarUrl ? (
                            <img
                              src={entry.user.avatarUrl}
                              alt={entry.user.fullName || "Avatar"}
                              referrerPolicy="no-referrer"
                              style={{ width: 36, height: 36, borderRadius: "50%", objectFit: "cover", flexShrink: 0 }}
                            />
                          ) : (
                            <div
                              style={{
                                width: 36,
                                height: 36,
                                borderRadius: "50%",
                                background: "#087f5b",
                                color: "#ffffff",
                                display: "grid",
                                placeItems: "center",
                                fontSize: 13,
                                fontWeight: 700,
                                flexShrink: 0,
                              }}
                            >
                              {(entry.user?.fullName || entry.user?.email || "U")[0]?.toUpperCase()}
                            </div>
                          )}
                          <div style={{ minWidth: 0, flex: 1 }}>
                            <div style={{ display: "flex", alignItems: "center", gap: 6, flexWrap: "wrap" }}>
                              <span style={{ fontSize: 13, fontWeight: 700, color: "#0f172a", overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
                                {entry.user?.fullName || "Người dùng"}
                              </span>
                              <span
                                style={{
                                  fontSize: 10,
                                  fontWeight: 700,
                                  padding: "1px 6px",
                                  borderRadius: 999,
                                  background: "#ecfdf5",
                                  color: "#047857",
                                  border: "1px solid #a7f3d0",
                                }}
                              >
                                {roleBadge}
                              </span>
                              {entry.user?.enterpriseName && (
                                <span
                                  style={{
                                    fontSize: 10,
                                    fontWeight: 600,
                                    padding: "1px 6px",
                                    borderRadius: 999,
                                    background: "#eef2ff",
                                    color: "#4338ca",
                                    border: "1px solid #c7d2fe",
                                  }}
                                >
                                  {entry.user.enterpriseName}
                                </span>
                              )}
                            </div>
                            <span style={{ fontSize: 11, color: "#64748b", display: "block", overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
                              {entry.user?.email}
                            </span>
                          </div>
                        </div>

                        {isCurrent ? (
                          <span style={{ fontSize: 11, fontWeight: 700, color: "#059669", display: "inline-flex", alignItems: "center", gap: 4, flexShrink: 0 }}>
                            <Check size={14} /> Đang dùng
                          </span>
                        ) : (
                          <div style={{ display: "flex", alignItems: "center", gap: 6, flexShrink: 0 }}>
                            <span
                              style={{
                                fontSize: 11,
                                fontWeight: 600,
                                color: "#087f5b",
                                padding: "4px 10px",
                                borderRadius: 6,
                                background: "#ffffff",
                                border: "1px solid #cbd5e1",
                              }}
                            >
                              Chuyển
                            </span>
                            <button
                              type="button"
                              onClick={(e) => handleRemoveSavedAccount(entry.user?.email || entry.user?.userId, e)}
                              title="Gỡ tài khoản này khỏi danh sách lưu"
                              style={{
                                width: 26,
                                height: 26,
                                borderRadius: 6,
                                border: "none",
                                background: "transparent",
                                color: "#94a3b8",
                                display: "grid",
                                placeItems: "center",
                                cursor: "pointer",
                              }}
                            >
                              <X size={14} />
                            </button>
                          </div>
                        )}
                      </div>
                    );
                  })}
                </div>
              </div>
            )}

            {/* Form đăng nhập thêm tài khoản khác trực tiếp tại chỗ */}
            <div style={{ borderTop: "1px dashed #e2e8f0", paddingTop: 14 }}>
              <span style={{ fontSize: 12, fontWeight: 700, color: "#0f172a", display: "block", marginBottom: 10 }}>
                Đăng nhập thêm tài khoản khác
              </span>

              {switchError && (
                <div
                  style={{
                    padding: "8px 12px",
                    borderRadius: 8,
                    background: "#fef2f2",
                    color: "#b91c1c",
                    border: "1px solid #fecaca",
                    fontSize: 12,
                    marginBottom: 12,
                  }}
                >
                  {switchError}
                </div>
              )}

              <form onSubmit={handleAddAndSwitchAccount} style={{ display: "flex", flexDirection: "column", gap: 10 }}>
                <div>
                  <label style={{ display: "block", fontSize: 12, fontWeight: 600, color: "#334155", marginBottom: 4 }}>
                    Email tài khoản
                  </label>
                  <input
                    type="email"
                    value={switchEmail}
                    onChange={(e) => setSwitchEmail(e.target.value)}
                    placeholder="nhap-email@livingdocs.vn"
                    className="ld-input w-full"
                    required
                  />
                </div>
                <div>
                  <label style={{ display: "block", fontSize: 12, fontWeight: 600, color: "#334155", marginBottom: 4 }}>
                    Mật khẩu
                  </label>
                  <div style={{ position: "relative" }}>
                    <input
                      type={showSwitchPassword ? "text" : "password"}
                      value={switchPassword}
                      onChange={(e) => setSwitchPassword(e.target.value)}
                      placeholder="Nhập mật khẩu"
                      className="ld-input w-full"
                      style={{ paddingRight: 38 }}
                      required
                    />
                    <button
                      type="button"
                      onClick={() => setShowSwitchPassword((v) => !v)}
                      title={showSwitchPassword ? "Ẩn mật khẩu" : "Hiện mật khẩu"}
                      style={{
                        position: "absolute",
                        right: 10,
                        top: "50%",
                        transform: "translateY(-50%)",
                        border: "none",
                        background: "transparent",
                        color: "#64748b",
                        cursor: "pointer",
                        padding: 2,
                        display: "grid",
                        placeItems: "center",
                      }}
                    >
                      {showSwitchPassword ? <EyeOff size={16} /> : <Eye size={16} />}
                    </button>
                  </div>
                </div>

                <div style={{ display: "flex", justifyContent: "flex-end", gap: 8, marginTop: 6 }}>
                  <button
                    type="button"
                    onClick={() => setShowSwitchAccountModal(false)}
                    className="ld-btn ld-btn-secondary"
                    style={{ fontSize: 13, padding: "8px 14px" }}
                  >
                    Đóng
                  </button>
                  <button
                    type="submit"
                    disabled={switchingAccount}
                    className="ld-btn ld-btn-primary"
                    style={{ fontSize: 13, padding: "8px 16px", gap: 6 }}
                  >
                    {switchingAccount ? (
                      <>
                        <RefreshCw size={14} className="animate-spin" />
                        Đang chuyển...
                      </>
                    ) : (
                      <>
                        <KeyRound size={14} />
                        Đăng nhập & Chuyển ngay
                      </>
                    )}
                  </button>
                </div>
              </form>
            </div>
          </div>
        </div>
      )}

      {/* IN-APP WARNING ALERT POPUP FROM ADMIN */}
      {activeWarningNotif && (
        <div
          role="alertdialog"
          aria-modal="true"
          style={{
            position: "fixed",
            inset: 0,
            background: "rgba(15, 23, 42, 0.55)",
            backdropFilter: "blur(3px)",
            zIndex: 9998,
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            padding: 16,
          }}
        >
          <div
            style={{
              width: "100%",
              maxWidth: 460,
              background: "#ffffff",
              borderRadius: 16,
              border: "2px solid #f59e0b",
              boxShadow: "0 20px 45px rgba(15, 23, 42, 0.25)",
              overflow: "hidden",
            }}
          >
            <div
              style={{
                padding: "14px 18px",
                background: "#fffbeb",
                borderBottom: "1px solid #fde68a",
                display: "flex",
                alignItems: "center",
                gap: 10,
              }}
            >
              <ShieldAlert size={20} style={{ color: "#d97706", flexShrink: 0 }} />
              <div style={{ fontSize: 15, fontWeight: 700, color: "#92400e" }}>
                {activeWarningNotif.title || "Cảnh cáo sử dụng trợ lý AI"}
              </div>
            </div>
            <div style={{ padding: "16px 18px", fontSize: 13.5, lineHeight: 1.55, color: "#1e293b" }}>
              {activeWarningNotif.message}
            </div>
            <div
              style={{
                padding: "12px 18px",
                background: "#f8fafc",
                borderTop: "1px solid #f1f5f9",
                display: "flex",
                justifyContent: "flex-end",
              }}
            >
              <button
                type="button"
                onClick={() => void handleMarkNotificationRead(activeWarningNotif)}
                className="ld-btn ld-btn-primary"
                style={{
                  background: "#d97706",
                  color: "#ffffff",
                  fontSize: 13,
                  fontWeight: 600,
                  padding: "8px 18px",
                  borderRadius: 8,
                }}
              >
                Tôi đã hiểu
              </button>
            </div>
          </div>
        </div>
      )}

      {/* FIXED FLOATING AI CHATBOT (AVAILABLE ON DASHBOARD & ALL INNER PAGES) */}
      <FloatingChatBot />
    </div>
  );
}
