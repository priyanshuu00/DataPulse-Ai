'use client';

import { useState } from 'react';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { Building2, Database, Loader2, Mail, Phone, ShieldCheck, User, Users } from 'lucide-react';
import { AxiosError } from 'axios';
import { toast } from 'sonner';
import { authService } from '../../../services/auth.service';
import { useAuth } from '../../../components/providers/AuthProvider';
import { GoogleSignInButton } from '../../../features/auth/components/GoogleSignInButton';
import { AuthResponse, UserRole } from '../../../types/auth';

const ACCOUNT_TYPES: { value: UserRole; title: string; description: string; icon: typeof User }[] = [
  { value: 'INDIVIDUAL', title: 'Personal', description: 'Solo workspace, your data only', icon: User },
  { value: 'COMPANY_ADMIN', title: 'Create Company', description: 'Own a company workspace', icon: Building2 },
  { value: 'COMPANY_EMPLOYEE', title: 'Join Company', description: 'Use a company invite code', icon: Users },
];

function errorMessage(error: unknown): string {
  const axiosError = error as AxiosError<{ message?: string }>;
  return axiosError?.response?.data?.message || 'Sign up failed. Please try again.';
}

export default function SignupPage() {
  const router = useRouter();
  const { signIn } = useAuth();

  const [accountType, setAccountType] = useState<UserRole>('INDIVIDUAL');
  const [mode, setMode] = useState<'email' | 'phone'>('email');
  const [name, setName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [companyName, setCompanyName] = useState('');
  const [inviteCode, setInviteCode] = useState('');
  const [phone, setPhone] = useState('');
  const [code, setCode] = useState('');
  const [otpSent, setOtpSent] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const companyReady =
    accountType === 'COMPANY_ADMIN'
      ? companyName.trim().length > 0
      : accountType === 'COMPANY_EMPLOYEE'
        ? inviteCode.trim().length > 0
        : true;

  const complete = (response: AuthResponse) => {
    signIn(response.token, response.user);
    if (response.user.inviteCode) {
      toast.success('Company created', {
        description: `Share invite code ${response.user.inviteCode} with your team.`,
      });
    } else {
      toast.success(`Welcome, ${response.user.name}`);
    }
    router.push('/datasets');
  };

  const handleSignup = async (event: React.FormEvent) => {
    event.preventDefault();
    setBusy(true);
    setError(null);
    try {
      complete(await authService.signup({
        name,
        email,
        password,
        accountType,
        companyName: accountType === 'COMPANY_ADMIN' ? companyName : undefined,
        inviteCode: accountType === 'COMPANY_EMPLOYEE' ? inviteCode : undefined,
      }));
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
      complete(await authService.verifyOtp({
        phone,
        code,
        name,
        accountType,
        companyName: accountType === 'COMPANY_ADMIN' ? companyName : undefined,
        inviteCode: accountType === 'COMPANY_EMPLOYEE' ? inviteCode : undefined,
      }));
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
      complete(await authService.google({
        idToken,
        accountType,
        companyName: accountType === 'COMPANY_ADMIN' ? companyName : undefined,
        inviteCode: accountType === 'COMPANY_EMPLOYEE' ? inviteCode : undefined,
      }));
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="min-h-screen flex items-center justify-center bg-slate-950 text-slate-100 p-4 font-mono">
      <div className="w-full max-w-lg p-6 rounded-lg border border-slate-800 bg-slate-900 space-y-5 shadow-2xl">
        <div className="text-center space-y-2">
          <div className="inline-flex h-12 w-12 items-center justify-center rounded-lg bg-blue-600 text-white font-bold mb-2 shadow-lg">
            <Database className="h-6 w-6" />
          </div>
          <h2 className="text-lg font-bold tracking-tight text-white">CREATE ACCOUNT</h2>
          <p className="text-xs text-slate-400">Choose how you want to use DataPulse AI</p>
        </div>

        <div className="grid grid-cols-3 gap-2">
          {ACCOUNT_TYPES.map((option) => {
            const Icon = option.icon;
            const selected = accountType === option.value;
            return (
              <button
                key={option.value}
                type="button"
                onClick={() => setAccountType(option.value)}
                className={`rounded-md border p-3 text-left transition-colors ${
                  selected
                    ? 'border-blue-500 bg-blue-500/10'
                    : 'border-slate-800 bg-slate-950 hover:border-slate-700'
                }`}
              >
                <Icon className={`h-4 w-4 ${selected ? 'text-blue-400' : 'text-slate-500'}`} />
                <div className="mt-1.5 text-[11px] font-semibold text-slate-200">{option.title}</div>
                <div className="mt-0.5 text-[10px] leading-tight text-slate-500">{option.description}</div>
              </button>
            );
          })}
        </div>

        {accountType === 'COMPANY_ADMIN' && (
          <div>
            <label className="block text-xs text-slate-400 mb-1">Company name</label>
            <input
              type="text"
              required
              value={companyName}
              onChange={(event) => setCompanyName(event.target.value)}
              placeholder="Acme Corp"
              className="w-full rounded border border-slate-800 bg-slate-950 px-3 py-2 text-xs text-slate-200 focus:outline-none focus:ring-1 focus:ring-blue-500"
            />
          </div>
        )}

        {accountType === 'COMPANY_EMPLOYEE' && (
          <div>
            <label className="block text-xs text-slate-400 mb-1">Invite code</label>
            <input
              type="text"
              required
              value={inviteCode}
              onChange={(event) => setInviteCode(event.target.value)}
              placeholder="ORG-XXXXXX"
              className="w-full rounded border border-slate-800 bg-slate-950 px-3 py-2 text-xs uppercase text-slate-200 focus:outline-none focus:ring-1 focus:ring-blue-500"
            />
          </div>
        )}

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
          <form onSubmit={handleSignup} className="space-y-3">
            <div>
              <label className="block text-xs text-slate-400 mb-1">Full name</label>
              <input
                type="text"
                required
                value={name}
                onChange={(event) => setName(event.target.value)}
                className="w-full rounded border border-slate-800 bg-slate-950 px-3 py-2 text-xs text-slate-200 focus:outline-none focus:ring-1 focus:ring-blue-500"
              />
            </div>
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
              <label className="block text-xs text-slate-400 mb-1">Password (min 8 characters)</label>
              <input
                type="password"
                required
                minLength={8}
                value={password}
                onChange={(event) => setPassword(event.target.value)}
                className="w-full rounded border border-slate-800 bg-slate-950 px-3 py-2 text-xs text-slate-200 focus:outline-none focus:ring-1 focus:ring-blue-500"
              />
            </div>
            <button
              type="submit"
              disabled={busy || !companyReady}
              className="w-full flex items-center justify-center gap-2 rounded bg-blue-600 hover:bg-blue-700 disabled:opacity-60 text-white py-2 text-xs font-semibold shadow transition-colors"
            >
              {busy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              Create Account
            </button>
          </form>
        ) : (
          <form onSubmit={handleVerifyOtp} className="space-y-3">
            <div>
              <label className="block text-xs text-slate-400 mb-1">Full name</label>
              <input
                type="text"
                required
                value={name}
                onChange={(event) => setName(event.target.value)}
                className="w-full rounded border border-slate-800 bg-slate-950 px-3 py-2 text-xs text-slate-200 focus:outline-none focus:ring-1 focus:ring-blue-500"
              />
            </div>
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
              disabled={busy || !otpSent || !companyReady}
              className="w-full flex items-center justify-center gap-2 rounded bg-blue-600 hover:bg-blue-700 disabled:opacity-60 text-white py-2 text-xs font-semibold shadow transition-colors"
            >
              {busy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              Verify & Create Account
            </button>
            <button
              type="button"
              onClick={handleSendOtp}
              disabled={busy || !phone || !companyReady}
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
          <GoogleSignInButton onCredential={handleGoogle} disabled={busy || !companyReady} />
        </div>

        <p className="text-center text-[11px] text-slate-400">
          Already registered?{' '}
          <Link href="/login" className="text-blue-400 hover:underline">
            Sign in
          </Link>
        </p>

        <div className="pt-3 border-t border-slate-800 text-center text-[10px] text-slate-500 flex items-center justify-center gap-1">
          <ShieldCheck className="h-3.5 w-3.5 text-blue-500" /> Your datasets stay scoped to you and your company
        </div>
      </div>
    </div>
  );
}
