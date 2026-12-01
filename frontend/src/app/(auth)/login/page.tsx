'use client';

import { useState } from 'react';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { Database, Loader2, Mail, Phone, ShieldCheck } from 'lucide-react';
import { AxiosError } from 'axios';
import { toast } from 'sonner';
import { authService } from '../../../services/auth.service';
import { useAuth } from '../../../components/providers/AuthProvider';
import { GoogleSignInButton } from '../../../features/auth/components/GoogleSignInButton';
import { AuthResponse } from '../../../types/auth';

function errorMessage(error: unknown): string {
  const axiosError = error as AxiosError<{ message?: string }>;
  return axiosError?.response?.data?.message || 'Authentication failed. Please try again.';
}

export default function LoginPage() {
  const router = useRouter();
  const { signIn } = useAuth();

  const [mode, setMode] = useState<'email' | 'phone'>('email');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [phone, setPhone] = useState('');
  const [code, setCode] = useState('');
  const [otpSent, setOtpSent] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const complete = (response: AuthResponse) => {
    signIn(response.token, response.user);
    toast.success(`Welcome back, ${response.user.name}`);
    router.push('/datasets');
  };

  const handleLogin = async (event: React.FormEvent) => {
    event.preventDefault();
    setBusy(true);
    setError(null);
    try {
      complete(await authService.login({ email, password }));
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const handleSendOtp = async () => {
    setBusy(true);
    setError(null);
    try {
      await authService.sendOtp(phone);
      setOtpSent(true);
      toast.success('OTP sent', { description: 'Check the API console in dev mode.' });
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const handleVerifyOtp = async (event: React.FormEvent) => {
    event.preventDefault();
    setBusy(true);
    setError(null);
    try {
      complete(await authService.verifyOtp({ phone, code }));
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const handleGoogle = async (idToken: string) => {
    setBusy(true);
    setError(null);
    try {
      complete(await authService.google({ idToken }));
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="min-h-screen flex items-center justify-center bg-slate-950 text-slate-100 p-4 font-mono">
      <div className="w-full max-w-sm p-6 rounded-lg border border-slate-800 bg-slate-900 space-y-5 shadow-2xl">
        <div className="text-center space-y-2">
          <div className="inline-flex h-12 w-12 items-center justify-center rounded-lg bg-blue-600 text-white font-bold mb-2 shadow-lg">
            <Database className="h-6 w-6" />
          </div>
          <h2 className="text-lg font-bold tracking-tight text-white">DATAPULSE AI</h2>
          <p className="text-xs text-slate-400">Sign in to your workspace</p>
        </div>

        <div className="grid grid-cols-2 gap-1 rounded-md border border-slate-800 p-1 text-xs">
          <button
            type="button"
            onClick={() => { setMode('email'); setError(null); }}
            className={`flex items-center justify-center gap-1.5 rounded py-1.5 ${mode === 'email' ? 'bg-blue-600 text-white' : 'text-slate-400 hover:text-slate-200'}`}
          >
            <Mail className="h-3.5 w-3.5" /> Email
          </button>
          <button
            type="button"
            onClick={() => { setMode('phone'); setError(null); }}
            className={`flex items-center justify-center gap-1.5 rounded py-1.5 ${mode === 'phone' ? 'bg-blue-600 text-white' : 'text-slate-400 hover:text-slate-200'}`}
          >
            <Phone className="h-3.5 w-3.5" /> Phone OTP
          </button>
        </div>

        {mode === 'email' ? (
          <form onSubmit={handleLogin} className="space-y-3">
            <div>
              <label className="block text-xs text-slate-400 mb-1">Email</label>
              <input
                type="email"
                required
                value={email}
                onChange={(event) => setEmail(event.target.value)}
                className="w-full rounded border border-slate-800 bg-slate-950 px-3 py-2 text-xs text-slate-200 focus:outline-none focus:ring-1 focus:ring-blue-500"
              />
            </div>
            <div>
              <label className="block text-xs text-slate-400 mb-1">Password</label>
              <input
                type="password"
                required
                value={password}
                onChange={(event) => setPassword(event.target.value)}
                className="w-full rounded border border-slate-800 bg-slate-950 px-3 py-2 text-xs text-slate-200 focus:outline-none focus:ring-1 focus:ring-blue-500"
              />
            </div>
            <button
              type="submit"
              disabled={busy}
              className="w-full flex items-center justify-center gap-2 rounded bg-blue-600 hover:bg-blue-700 disabled:opacity-60 text-white py-2 text-xs font-semibold shadow transition-colors"
            >
              {busy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              Sign In
            </button>
          </form>
        ) : (
          <form onSubmit={handleVerifyOtp} className="space-y-3">
            <div>
              <label className="block text-xs text-slate-400 mb-1">Phone</label>
              <input
                type="tel"
                required
                value={phone}
                onChange={(event) => setPhone(event.target.value)}
                placeholder="+1 555 000 0000"
                className="w-full rounded border border-slate-800 bg-slate-950 px-3 py-2 text-xs text-slate-200 focus:outline-none focus:ring-1 focus:ring-blue-500"
              />
            </div>
            {otpSent && (
              <div>
                <label className="block text-xs text-slate-400 mb-1">6-digit code</label>
                <input
                  inputMode="numeric"
                  maxLength={6}
                  required
                  value={code}
                  onChange={(event) => setCode(event.target.value)}
                  className="w-full rounded border border-slate-800 bg-slate-950 px-3 py-2 text-xs tracking-[0.5em] text-slate-200 focus:outline-none focus:ring-1 focus:ring-blue-500"
                />
              </div>
            )}
            <button
              type="submit"
              disabled={busy || !otpSent}
              className="w-full flex items-center justify-center gap-2 rounded bg-blue-600 hover:bg-blue-700 disabled:opacity-60 text-white py-2 text-xs font-semibold shadow transition-colors"
            >
              {busy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              Verify & Sign In
            </button>
            <button
              type="button"
              onClick={handleSendOtp}
              disabled={busy || !phone}
              className="w-full rounded border border-slate-700 py-2 text-xs text-slate-300 hover:bg-slate-800 disabled:opacity-60"
            >
              {otpSent ? 'Resend OTP' : 'Send OTP'}
            </button>
          </form>
        )}

        {error && (
          <p className="rounded border border-rose-500/30 bg-rose-500/10 p-2 text-[11px] text-rose-400">{error}</p>
        )}

        <div className="space-y-3">
          <div className="flex items-center gap-2 text-[10px] text-slate-600">
            <div className="h-px flex-1 bg-slate-800" /> OR <div className="h-px flex-1 bg-slate-800" />
          </div>
          <GoogleSignInButton onCredential={handleGoogle} disabled={busy} />
        </div>

        <p className="text-center text-[11px] text-slate-400">
          No account?{' '}
          <Link href="/signup" className="text-blue-400 hover:underline">
            Create one
          </Link>
        </p>

        <div className="pt-3 border-t border-slate-800 text-center text-[10px] text-slate-500 flex items-center justify-center gap-1">
          <ShieldCheck className="h-3.5 w-3.5 text-blue-500" /> JWT-secured multi-tenant workspace
        </div>
      </div>
    </div>
  );
}
