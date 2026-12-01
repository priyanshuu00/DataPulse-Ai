export type UserRole = 'INDIVIDUAL' | 'COMPANY_EMPLOYEE' | 'COMPANY_ADMIN';

export interface AuthUser {
  id: string;
  name: string;
  email: string | null;
  phone: string | null;
  role: UserRole;
  organizationId: string | null;
  organizationName: string | null;
  inviteCode: string | null;
}

export interface AuthResponse {
  token: string;
  user: AuthUser;
}

export interface SignupInput {
  name: string;
  email: string;
  password: string;
  phone?: string;
  accountType: UserRole;
  companyName?: string;
  inviteCode?: string;
}

export interface LoginInput {
  email: string;
  password: string;
}

export interface GoogleAuthInput {
  idToken: string;
  accountType?: UserRole;
  companyName?: string;
  inviteCode?: string;
}

export interface VerifyOtpInput {
  phone: string;
  code: string;
  name?: string;
  accountType?: UserRole;
  companyName?: string;
  inviteCode?: string;
}
