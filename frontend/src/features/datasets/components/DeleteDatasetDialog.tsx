'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import { AlertTriangle, Loader2, Trash2, X } from 'lucide-react';
import { AxiosError } from 'axios';
import { toast } from 'sonner';
import { datasetService } from '../../../services/dataset.service';

interface DeleteDatasetDialogProps {
  datasetId: string;
  datasetName: string;
  onClose: () => void;
  onDeleted?: () => void;
}

function errorMessage(error: unknown): string {
  const axiosError = error as AxiosError<{ message?: string }>;
  return axiosError?.response?.data?.message || 'Failed to delete dataset. Please try again.';
}

export function DeleteDatasetDialog({
  datasetId,
  datasetName,
  onClose,
  onDeleted,
}: DeleteDatasetDialogProps) {
  const queryClient = useQueryClient();

  const mutation = useMutation({
    mutationFn: () => datasetService.deleteDataset(datasetId),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['datasets'] });
      // Drop any cached detail/schema/preview data for the removed dataset.
      queryClient.removeQueries({ predicate: (query) => query.queryKey.includes(datasetId) });
      toast.success(`Dataset "${datasetName}" deleted`);
      onClose();
      onDeleted?.();
    },
    onError: (error) => toast.error(errorMessage(error)),
  });

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label="Delete dataset confirmation"
      className="fixed inset-0 z-50 flex items-center justify-center bg-slate-950/60 backdrop-blur-sm p-4"
      onClick={() => !mutation.isPending && onClose()}
    >
      <div
        className="w-full max-w-md rounded-lg border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-950 p-6 shadow-xl"
        onClick={(event) => event.stopPropagation()}
      >
        <div className="flex items-center justify-between border-b border-slate-200 dark:border-slate-800 pb-3 mb-4">
          <div className="flex items-center gap-2">
            <Trash2 className="h-5 w-5 text-rose-500" />
            <h3 className="text-sm font-bold text-slate-900 dark:text-slate-100 uppercase font-mono">
              Delete Dataset
            </h3>
          </div>
          <button
            onClick={onClose}
            disabled={mutation.isPending}
            className="text-slate-400 hover:text-slate-600 dark:hover:text-slate-200 disabled:opacity-50"
            aria-label="Close dialog"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        <div className="space-y-3 font-mono text-xs">
          <p className="text-slate-700 dark:text-slate-300">
            Permanently delete <span className="font-bold text-slate-900 dark:text-slate-100">{datasetName}</span>?
          </p>
          <div className="flex items-start gap-2 rounded-md border border-amber-500/30 bg-amber-500/10 p-3 text-[11px] text-amber-700 dark:text-amber-400">
            <AlertTriangle className="h-4 w-4 shrink-0" />
            <span>
              Dataset metadata, inferred schemas, and all uploaded files will be permanently removed. This
              action cannot be undone.
            </span>
          </div>
          {mutation.isError && (
            <p className="rounded-md border border-rose-500/30 bg-rose-500/10 p-2.5 text-[11px] text-rose-600 dark:text-rose-400">
              {errorMessage(mutation.error)}
            </p>
          )}
        </div>

        <div className="mt-5 flex items-center justify-end gap-2">
          <button
            type="button"
            onClick={onClose}
            disabled={mutation.isPending}
            className="px-3 py-1.5 text-xs font-mono rounded-md border border-slate-300 dark:border-slate-700 text-slate-600 dark:text-slate-300 hover:bg-slate-50 dark:hover:bg-slate-900 disabled:opacity-50"
          >
            Cancel
          </button>
          <button
            type="button"
            onClick={() => mutation.mutate()}
            disabled={mutation.isPending}
            className="inline-flex items-center gap-2 px-3 py-1.5 text-xs font-mono font-semibold rounded-md bg-rose-600 text-white hover:bg-rose-700 disabled:opacity-60"
          >
            {mutation.isPending && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
            {mutation.isPending ? 'Deleting...' : 'Confirm Delete'}
          </button>
        </div>
      </div>
    </div>
  );
}
