import { apiClient } from '../lib/api/client';
import {
  AuthResponse,
  AuthUser,
  GoogleAuthInput,
  LoginInput,
  SignupInput,
  VerifyOtpInput,
} from '../types/auth';

export const authService = {
  signup: async (input: SignupInput): Promise<AuthResponse> => {
    const { data } = await apiClient.post<AuthResponse>('/auth/signup', input);
    return data;
  },

  login: async (input: LoginInput): Promise<AuthResponse> => {
    const { data } = await apiClient.post<AuthResponse>('/auth/login', input);
    return data;
  },

  google: async (input: GoogleAuthInput): Promise<AuthResponse> => {
    const { data } = await apiClient.post<AuthResponse>('/auth/google', input);
    return data;
  },

  sendOtp: async (phone: string): Promise<void> => {
    await apiClient.post('/auth/phone/send-otp', { phone });
  },

  verifyOtp: async (input: VerifyOtpInput): Promise<AuthResponse> => {
    const { data } = await apiClient.post<AuthResponse>('/auth/phone/verify-otp', input);
    return data;
  },

  me: async (): Promise<AuthUser> => {
    const { data } = await apiClient.get<AuthUser>('/auth/me');
    return data;
  },
};
