import axios from 'axios';
import { AUTH_TOKEN_KEY } from '../auth-token';

const baseURL = process.env.NEXT_PUBLIC_API_BASE_URL || 'http://localhost:8081/api/v1';

export const apiClient = axios.create({
  baseURL,
  headers: {
    'Content-Type': 'application/json',
  },
  timeout: 30000,
});

apiClient.interceptors.request.use(
  (config) => {
    // Attach the JWT from the browser session when present.
    if (typeof window !== 'undefined') {
      const token = localStorage.getItem(AUTH_TOKEN_KEY);
      if (token) {
        config.headers['Authorization'] = `Bearer ${token}`;
      }
    }

    // Generate trace correlation headers if not present
    if (!config.headers['X-Correlation-ID']) {
      config.headers['X-Correlation-ID'] = crypto.randomUUID();
    }
    if (!config.headers['X-Trace-ID']) {
      config.headers['X-Trace-ID'] = crypto.randomUUID();
    }
    return config;
  },
  (error) => Promise.reject(error)
);

apiClient.interceptors.response.use(
  (response) => response,
  (error) => {
    const status = error.response?.status;

    if (status === 401 && typeof window !== 'undefined') {
      localStorage.removeItem(AUTH_TOKEN_KEY);
      const path = window.location.pathname;
      if (!path.startsWith('/login') && !path.startsWith('/signup')) {
        window.location.href = '/login';
      }
    }

    const errorDetails = error.response?.data?.message || error.response?.data?.error || error.message;
    console.error(`[API Error] ${error.config?.method?.toUpperCase()} ${error.config?.url}:`, errorDetails);
    return Promise.reject(error);
  }
);
