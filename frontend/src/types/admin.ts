import type { UserRole } from './auth';

export type AdminUserStatus = 'ACTIVE' | 'SUSPENDED';

export type AuthProvider = 'EMAIL' | 'GOOGLE' | 'PHONE';

export interface AdminOverview {
  organizationId: string;
  organizationName: string;
  inviteCode: string;
  totalMembers: number;
  activeMembers: number;
  suspendedMembers: number;
  totalDatasets: number;
  totalRowsProcessed: number;
  totalStorageBytes: number;
}

export interface AdminUser {
  id: string;
  name: string;
  email: string | null;
  phone: string | null;
  authProvider: AuthProvider;
  role: UserRole;
  status: AdminUserStatus;
  datasetCount: number;
  createdAt: string;
}

export interface AdminDataset {
  id: string;
  name: string;
  ownerId: string | null;
  ownerName: string | null;
  ownerEmail: string | null;
  ownerPhone: string | null;
  status: string;
  rowCount: number | null;
  createdAt: string;
}

export interface InviteCodeResponse {
  inviteCode: string;
}
