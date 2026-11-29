import { apiClient } from "./apiClient";

export interface NotificationItem {
  notificationId: number;
  userId?: number;
  workspaceId?: number | null;
  type: string;
  title: string;
  message: string;
  referenceType?: string | null;
  referenceId?: number | null;
  isRead: boolean;
  createdAt: string;
}

export interface NotificationListResponse {
  unreadCount: number;
  notifications: NotificationItem[];
}

export interface NotificationUnreadResponse {
  unreadCount: number;
}

export interface ListNotificationsParams {
  unreadOnly?: boolean;
  limit?: number;
}

export const notificationService = {
  async getNotifications(
    params?: ListNotificationsParams
  ): Promise<NotificationListResponse> {
    const { data } = await apiClient.get<NotificationListResponse>(
      "/api/notifications",
      {
        params: {
          unreadOnly: params?.unreadOnly ?? false,
          limit: params?.limit ?? 20,
        },
      }
    );
    return {
      unreadCount: Number(data?.unreadCount ?? 0),
      notifications: Array.isArray(data?.notifications) ? data.notifications : [],
    };
  },

  async markAsRead(notificationId: number): Promise<NotificationUnreadResponse> {
    const { data } = await apiClient.patch<NotificationUnreadResponse>(
      `/api/notifications/${notificationId}/read`
    );
    return { unreadCount: Number(data?.unreadCount ?? 0) };
  },

  async markAllAsRead(): Promise<NotificationUnreadResponse> {
    const { data } = await apiClient.patch<NotificationUnreadResponse>(
      "/api/notifications/read-all"
    );
    return { unreadCount: Number(data?.unreadCount ?? 0) };
  },
};

export default notificationService;
