import { apiClient } from '../lib/api/client';
import {
  AdminDataset,
  AdminOverview,
  AdminUser,
  AdminUserStatus,
  InviteCodeResponse,
} from '../types/admin';

export const adminService = {
  getOverview: async (): Promise<AdminOverview> => {
    const { data } = await apiClient.get<AdminOverview>('/admin/overview');
    return data;
  },

  getUsers: async (): Promise<AdminUser[]> => {
    const { data } = await apiClient.get<AdminUser[]>('/admin/users');
    return data;
  },

  updateUserStatus: async (
    userId: string,
    status: AdminUserStatus
  ): Promise<AdminUser> => {
    const { data } = await apiClient.patch<AdminUser>(
      `/admin/users/${userId}/status`,
      { status }
    );
    return data;
  },

  regenerateInviteCode: async (): Promise<InviteCodeResponse> => {
    const { data } = await apiClient.post<InviteCodeResponse>(
      '/admin/invite-code/regenerate'
    );
    return data;
  },

  getCompanyDatasets: async (): Promise<AdminDataset[]> => {
    const { data } = await apiClient.get<AdminDataset[]>('/admin/datasets');
    return data;
  },
};
