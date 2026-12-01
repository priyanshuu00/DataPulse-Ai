'use client';

import { useEffect, useRef } from 'react';

interface GoogleCredentialResponse {
  credential: string;
}

interface GoogleIdentity {
  accounts: {
    id: {
      initialize: (config: {
        client_id: string;
        callback: (response: GoogleCredentialResponse) => void;
      }) => void;
      renderButton: (element: HTMLElement, options: Record<string, unknown>) => void;
    };
  };
}

declare global {
  interface Window {
    google?: GoogleIdentity;
  }
}

interface GoogleSignInButtonProps {
  onCredential: (idToken: string) => void;
  disabled?: boolean;
}

export function GoogleSignInButton({ onCredential, disabled }: GoogleSignInButtonProps) {
  const clientId = process.env.NEXT_PUBLIC_GOOGLE_CLIENT_ID;
  const containerRef = useRef<HTMLDivElement>(null);
  const callbackRef = useRef(onCredential);

  useEffect(() => {
    callbackRef.current = onCredential;
  }, [onCredential]);

  useEffect(() => {
    if (!clientId || disabled) {
      return;
    }
    let cancelled = false;

    const renderButton = () => {
      if (cancelled || !containerRef.current || !window.google) {
        return;
      }
      window.google.accounts.id.initialize({
        client_id: clientId,
        callback: (response) => callbackRef.current(response.credential),
      });
      containerRef.current.innerHTML = '';
      window.google.accounts.id.renderButton(containerRef.current, {
        theme: 'filled_black',
        size: 'large',
        shape: 'rectangular',
        width: 320,
      });
    };

    if (window.google?.accounts?.id) {
      queueMicrotask(renderButton);
      return () => {
        cancelled = true;
      };
    }

    const existing = document.getElementById('google-gsi-script') as HTMLScriptElement | null;
    const script = existing ?? document.createElement('script');
    if (!existing) {
      script.id = 'google-gsi-script';
      script.src = 'https://accounts.google.com/gsi/client';
      script.async = true;
      document.body.appendChild(script);
    }
    script.addEventListener('load', renderButton);

    return () => {
      cancelled = true;
      script.removeEventListener('load', renderButton);
    };
  }, [clientId, disabled]);

  if (!clientId || disabled) {
    return (
      <button
        type="button"
        disabled
        title={
          disabled
            ? 'Complete the form above first'
            : 'Google sign-in is not configured (set NEXT_PUBLIC_GOOGLE_CLIENT_ID)'
        }
        className="w-full rounded border border-slate-800 bg-slate-900 px-3 py-2 text-xs font-mono text-slate-500 cursor-not-allowed"
      >
        Continue with Google
      </button>
    );
  }

  return <div ref={containerRef} className="flex min-h-[40px] justify-center" />;
}
