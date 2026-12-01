'use client';

import { useEffect } from 'react';
import { useRouter } from 'next/navigation';
import Link from 'next/link';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Copy, Loader2, RefreshCw, ShieldCheck, Users, Database, Rows3 } from 'lucide-react';
import { toast } from 'sonner';
import { useAuth } from '../../../components/providers/AuthProvider';
import { adminService } from '../../../services/admin.service';
import { StatusBadge } from '../../../components/common/StatusBadge';
import { CardSkeleton, TableSkeleton } from '../../../components/ui/Skeletons';
import { EmptyState } from '../../../components/common/EmptyState';
import { formatBytes, formatDate } from '../../../lib/utils';

export default function AdminPage() {
  const { user, isLoading } = useAuth();
  const router = useRouter();

  useEffect(() => {
    if (!isLoading && user && user.role !== 'COMPANY_ADMIN') {
      router.replace('/datasets');
    }
  }, [isLoading, user, router]);

  if (isLoading) {
    return (
      <div className="flex items-center justify-center py-24 text-slate-400 font-mono text-xs">
        Loading administration console…
      </div>
    );
  }

  if (!user || user.role !== 'COMPANY_ADMIN') {
    return null;
  }

  return <AdminDashboard currentUserId={user.id} />;
}

function AdminDashboard({ currentUserId }: { currentUserId: string }) {
  const queryClient = useQueryClient();

  const overview = useQuery({ queryKey: ['admin', 'overview'], queryFn: adminService.getOverview });
  const users = useQuery({ queryKey: ['admin', 'users'], queryFn: adminService.getUsers });
  const datasets = useQuery({ queryKey: ['admin', 'datasets'], queryFn: adminService.getCompanyDatasets });

  const statusMutation = useMutation({
    mutationFn: ({ userId, status }: { userId: string; status: 'ACTIVE' | 'SUSPENDED' }) =>
      adminService.updateUserStatus(userId, status),
    onSuccess: (updated) => {
      toast.success(`${updated.name} is now ${updated.status.toLowerCase()}`);
      queryClient.invalidateQueries({ queryKey: ['admin'] });
    },
    onError: () => toast.error('Could not update that member. Please try again.'),
  });

  const inviteMutation = useMutation({
    mutationFn: adminService.regenerateInviteCode,
    onSuccess: (data) => {
      toast.success(`New invite code: ${data.inviteCode}`);
      queryClient.invalidateQueries({ queryKey: ['admin'] });
    },
    onError: () => toast.error('Could not regenerate the invite code.'),
  });

  const handleRegenerate = () => {
    if (window.confirm('Regenerate the invite code? The current code will stop working immediately.')) {
      inviteMutation.mutate();
    }
  };

  const handleCopy = async (code: string) => {
    try {
      await navigator.clipboard.writeText(code);
      toast.success('Invite code copied');
    } catch {
      toast.error('Copy failed — select the code manually.');
    }
  };

  const pendingUserId = statusMutation.isPending ? statusMutation.variables?.userId : undefined;

  return (
    <div className="space-y-6 font-mono">
      <div className="flex flex-col sm:flex-row sm:items-center sm:justify-between gap-3 border-b border-slate-200 dark:border-slate-800 pb-4">
        <div>
          <h1 className="text-xl font-bold tracking-tight text-slate-900 dark:text-slate-100 flex items-center gap-2">
            <ShieldCheck className="h-5 w-5 text-amber-500" /> COMPANY ADMINISTRATION
          </h1>
          <p className="text-xs text-slate-500 mt-0.5">
            {overview.data?.organizationName || 'Your organization'} · tenant-scoped access
          </p>
        </div>
      </div>

      {/* Invite code */}
      <div className="p-5 rounded-lg border border-amber-500/20 bg-amber-500/5 space-y-3">
        <div className="flex items-center justify-between gap-3 flex-wrap">
          <div>
            <div className="text-[11px] uppercase text-amber-600 dark:text-amber-400 font-bold">
              Organization Invite Code
            </div>
            <p className="text-[11px] text-slate-500 mt-0.5">
              Share this code so teammates can join your company workspace.
            </p>
          </div>
          <div className="flex items-center gap-2">
            <code className="px-3 py-1.5 rounded border border-amber-500/30 bg-white dark:bg-slate-950 text-sm font-bold tracking-widest text-slate-900 dark:text-slate-100">
              {overview.data?.inviteCode || '—'}
            </code>
            <button
              type="button"
              onClick={() => overview.data && handleCopy(overview.data.inviteCode)}
              disabled={!overview.data}
              className="flex items-center gap-1.5 h-8 px-2.5 rounded border border-slate-200 dark:border-slate-800 text-xs text-slate-600 dark:text-slate-300 hover:bg-slate-100 dark:hover:bg-slate-900 disabled:opacity-50"
            >
              <Copy className="h-3.5 w-3.5" /> Copy
            </button>
            <button
              type="button"
              onClick={handleRegenerate}
              disabled={inviteMutation.isPending}
              className="flex items-center gap-1.5 h-8 px-2.5 rounded bg-amber-600 text-white text-xs font-semibold hover:bg-amber-500 disabled:opacity-50"
            >
              {inviteMutation.isPending ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : (
                <RefreshCw className="h-3.5 w-3.5" />
              )}
              Regenerate
            </button>
          </div>
        </div>
      </div>

      {/* KPI strip */}
      <div className="grid grid-cols-2 lg:grid-cols-4 gap-4">
        {overview.isLoading || !overview.data ? (
          Array.from({ length: 4 }).map((_, i) => <CardSkeleton key={i} />)
        ) : (
          <>
            <Kpi
              label="TOTAL MEMBERS"
              value={overview.data.totalMembers}
              icon={<Users className="h-4 w-4 text-blue-500" />}
              hint={`${overview.data.activeMembers} active · ${overview.data.suspendedMembers} suspended`}
            />
            <Kpi
              label="DATASETS"
              value={overview.data.totalDatasets}
              icon={<Database className="h-4 w-4 text-emerald-500" />}
              hint="Across all members"
            />
            <Kpi
              label="ROWS PROCESSED"
              value={overview.data.totalRowsProcessed.toLocaleString()}
              icon={<Rows3 className="h-4 w-4 text-purple-500" />}
              hint="Latest versions"
            />
            <Kpi
              label="STORAGE USED"
              value={formatBytes(overview.data.totalStorageBytes)}
              icon={<Database className="h-4 w-4 text-amber-500" />}
              hint="Object storage"
            />
          </>
        )}
      </div>

      {/* Employees */}
      <section className="p-5 rounded-lg border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-950 space-y-4">
        <h2 className="text-xs font-bold uppercase text-slate-700 dark:text-slate-300">Employees</h2>
        {users.isLoading ? (
          <TableSkeleton rows={4} />
        ) : !users.data || users.data.length === 0 ? (
          <EmptyState title="No employees yet" description="Invite teammates with the code above." />
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-left text-xs">
              <thead className="bg-slate-50 dark:bg-slate-900 text-slate-500 uppercase border-b border-slate-200 dark:border-slate-800">
                <tr>
                  <th className="p-2.5">Member</th>
                  <th className="p-2.5">Contact</th>
                  <th className="p-2.5">Role</th>
                  <th className="p-2.5">Datasets</th>
                  <th className="p-2.5">Status</th>
                  <th className="p-2.5">Joined</th>
                  <th className="p-2.5 text-right">Action</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100 dark:divide-slate-900">
                {users.data.map((member) => {
                  const isSelf = member.id === currentUserId;
                  return (
                    <tr key={member.id} className="text-slate-700 dark:text-slate-300">
                      <td className="p-2.5 font-semibold">
                        {member.name}
                        {isSelf && <span className="ml-1.5 text-[9px] text-amber-500">(you)</span>}
                      </td>
                      <td className="p-2.5 text-slate-500">{member.email || member.phone || '—'}</td>
                      <td className="p-2.5 text-[10px] uppercase text-slate-500">
                        {member.role.replace('_', ' ')}
                      </td>
                      <td className="p-2.5">{member.datasetCount}</td>
                      <td className="p-2.5">
                        <span
                          className={`px-1.5 py-0.5 text-[10px] font-semibold border rounded ${
                            member.status === 'ACTIVE'
                              ? 'bg-emerald-500/10 text-emerald-600 border-emerald-500/20'
                              : 'bg-rose-500/10 text-rose-600 border-rose-500/20'
                          }`}
                        >
                          {member.status}
                        </span>
                      </td>
                      <td className="p-2.5 text-slate-500">{formatDate(member.createdAt)}</td>
                      <td className="p-2.5 text-right">
                        <button
                          type="button"
                          disabled={isSelf || pendingUserId === member.id}
                          onClick={() =>
                            statusMutation.mutate({
                              userId: member.id,
                              status: member.status === 'ACTIVE' ? 'SUSPENDED' : 'ACTIVE',
                            })
                          }
                          className={`h-7 px-2 rounded border text-[10px] font-semibold disabled:opacity-40 disabled:cursor-not-allowed ${
                            member.status === 'ACTIVE'
                              ? 'border-rose-500/30 text-rose-600 hover:bg-rose-500/10'
                              : 'border-emerald-500/30 text-emerald-600 hover:bg-emerald-500/10'
                          }`}
                        >
                          {pendingUserId === member.id
                            ? 'Saving…'
                            : member.status === 'ACTIVE'
                              ? 'Suspend'
                              : 'Activate'}
                        </button>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </section>

      {/* Datasets */}
      <section className="p-5 rounded-lg border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-950 space-y-4">
        <h2 className="text-xs font-bold uppercase text-slate-700 dark:text-slate-300">Company Datasets</h2>
        {datasets.isLoading ? (
          <TableSkeleton rows={4} />
        ) : !datasets.data || datasets.data.length === 0 ? (
          <EmptyState title="No datasets" description="Datasets uploaded by your team will appear here." />
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-left text-xs">
              <thead className="bg-slate-50 dark:bg-slate-900 text-slate-500 uppercase border-b border-slate-200 dark:border-slate-800">
                <tr>
                  <th className="p-2.5">Dataset</th>
                  <th className="p-2.5">Owner</th>
                  <th className="p-2.5">Status</th>
                  <th className="p-2.5">Rows</th>
                  <th className="p-2.5">Created</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100 dark:divide-slate-900">
                {datasets.data.map((dataset) => (
                  <tr key={dataset.id} className="text-slate-700 dark:text-slate-300">
                    <td className="p-2.5">
                      <Link
                        href={`/datasets/${dataset.id}`}
                        className="font-semibold text-blue-600 hover:underline"
                      >
                        {dataset.name}
                      </Link>
                    </td>
                    <td className="p-2.5 text-slate-500">
                      {dataset.ownerName || '—'}
                      <div className="text-[10px] text-slate-400">
                        {dataset.ownerEmail || dataset.ownerPhone || ''}
                      </div>
                    </td>
                    <td className="p-2.5">
                      <StatusBadge status={dataset.status} />
                    </td>
                    <td className="p-2.5">
                      {dataset.rowCount != null ? dataset.rowCount.toLocaleString() : '—'}
                    </td>
                    <td className="p-2.5 text-slate-500">{formatDate(dataset.createdAt)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
    </div>
  );
}

function Kpi({
  label,
  value,
  icon,
  hint,
}: {
  label: string;
  value: string | number;
  icon: React.ReactNode;
  hint: string;
}) {
  return (
    <div className="p-4 rounded-lg border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-950 space-y-2">
      <div className="flex items-center justify-between text-slate-500 text-xs">
        <span>{label}</span>
        {icon}
      </div>
      <div className="text-2xl font-bold text-slate-900 dark:text-slate-100">{value}</div>
      <div className="text-[11px] text-slate-500">{hint}</div>
    </div>
  );
}
