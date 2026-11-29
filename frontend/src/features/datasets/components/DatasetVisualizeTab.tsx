'use client';

import { useMemo, useState } from 'react';
import {
  Area,
  AreaChart,
  Bar,
  BarChart,
  CartesianGrid,
  Cell,
  Legend,
  Line,
  LineChart,
  Pie,
  PieChart,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { BarChart3, PieChart as PieIcon, Sparkles } from 'lucide-react';
import { ColumnMetadata } from '../../../types/dataset';
import {
  Aggregation,
  ChartConfig,
  ChartType,
  MAX_BAR_CATEGORIES,
  MAX_LINE_POINTS,
  MAX_PIE_SLICES,
  ROW_COUNT,
  buildChartData,
  defaultChartConfig,
  detectPresets,
  isNumericColumn,
  sameConfig,
} from './chartUtils';

interface DatasetVisualizeTabProps {
  columns: ColumnMetadata[];
  rows: Record<string, unknown>[];
  rowCount?: number | null;
}

const COLORS = [
  '#2563eb',
  '#0ea5e9',
  '#8b5cf6',
  '#f59e0b',
  '#10b981',
  '#ef4444',
  '#6366f1',
  '#14b8a6',
];

const TOOLTIP_STYLE = {
  backgroundColor: '#0f172a',
  borderColor: '#334155',
  color: '#f8fafc',
  fontSize: '12px',
};

const SELECT_CLASS =
  'w-full rounded-md border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-950 px-2 py-1.5 text-xs font-mono text-slate-700 dark:text-slate-200 focus:outline-none focus:ring-1 focus:ring-blue-500';

const formatTick = (value: unknown) => {
  const text = String(value);
  return text.length > 16 ? `${text.slice(0, 16)}…` : text;
};

const formatMetric = (value: unknown) => {
  const num = typeof value === 'number' ? value : Number(value);
  if (!Number.isFinite(num)) return String(value);
  if (Math.abs(num) >= 1_000_000) return `${(num / 1_000_000).toFixed(1)}M`;
  if (Math.abs(num) >= 1_000) return `${(num / 1_000).toFixed(1)}k`;
  return Number.isInteger(num) ? String(num) : num.toFixed(1);
};

const sliceColor = (name: string, index: number) =>
  name === 'Other' ? '#94a3b8' : COLORS[index % COLORS.length];

export function DatasetVisualizeTab({ columns, rows, rowCount }: DatasetVisualizeTabProps) {
  const [config, setConfig] = useState<ChartConfig>(() => defaultChartConfig(columns, rows));

  const presets = useMemo(() => detectPresets(columns, rows), [columns, rows]);
  const numericColumns = useMemo(() => columns.filter(isNumericColumn), [columns]);
  const result = useMemo(() => buildChartData(rows, config, columns), [rows, config, columns]);

  if (columns.length === 0) {
    return (
      <div className="p-8 text-center border border-dashed rounded-lg font-mono text-xs text-slate-400">
        No schema columns available, so there is nothing to visualize yet.
      </div>
    );
  }

  const useRowCount = config.yKey === ROW_COUNT;

  const changeChartType = (chartType: ChartType) =>
    setConfig((prev) => ({ ...prev, chartType }));

  const changeXKey = (xKey: string) => setConfig((prev) => ({ ...prev, xKey }));

  const changeYKey = (yKey: string) =>
    setConfig((prev) => ({
      ...prev,
      yKey,
      aggregation: yKey === ROW_COUNT ? 'count' : prev.aggregation,
    }));

  const changeAggregation = (aggregation: Aggregation) =>
    setConfig((prev) => ({ ...prev, aggregation }));

  return (
    <div className="p-5 rounded-lg border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-950 space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 className="text-xs font-mono font-bold text-slate-700 dark:text-slate-300 uppercase flex items-center gap-2">
          <BarChart3 className="h-4 w-4 text-blue-500" /> Interactive Visualization
        </h3>
        <span className="text-[11px] font-mono text-slate-400">
          Charting {rows.length}
          {rowCount != null && rowCount > 0 ? ` of ${rowCount}` : ''} sampled rows
          {result.truncated &&
            ` · Top ${config.chartType === 'pie' ? MAX_PIE_SLICES : MAX_BAR_CATEGORIES} of ${result.totalCategories} categories grouped as "Other"`}
          {result.downsampled && ` · Downsampled to ${MAX_LINE_POINTS} points`}
        </span>
      </div>

      {presets.length > 0 && (
        <div className="flex flex-wrap items-center gap-2">
          <span className="text-[10px] font-mono uppercase text-slate-400 flex items-center gap-1">
            <Sparkles className="h-3 w-3" /> Suggested
          </span>
          {presets.map((preset) => {
            const isActive = sameConfig(preset, config);
            return (
              <button
                key={preset.id}
                type="button"
                onClick={() =>
                  setConfig({
                    chartType: preset.chartType,
                    xKey: preset.xKey,
                    yKey: preset.yKey,
                    aggregation: preset.aggregation,
                  })
                }
                className={`rounded-full border px-2.5 py-1 text-[11px] font-mono transition-colors ${
                  isActive
                    ? 'border-blue-500/40 bg-blue-500/10 text-blue-600 dark:text-blue-400'
                    : 'border-slate-200 dark:border-slate-800 text-slate-500 hover:bg-slate-50 dark:hover:bg-slate-900'
                }`}
              >
                {preset.label}
              </button>
            );
          })}
        </div>
      )}

      <div className="grid grid-cols-2 lg:grid-cols-4 gap-3 font-mono text-[11px]">
        <label className="space-y-1">
          <span className="text-slate-400 uppercase">Chart Type</span>
          <select
            className={SELECT_CLASS}
            value={config.chartType}
            onChange={(event) => changeChartType(event.target.value as ChartType)}
          >
            <option value="bar">Bar</option>
            <option value="line">Line</option>
            <option value="area">Area</option>
            <option value="pie">Pie</option>
          </select>
        </label>

        <label className="space-y-1">
          <span className="text-slate-400 uppercase">X-Axis / Category</span>
          <select
            className={SELECT_CLASS}
            value={config.xKey}
            onChange={(event) => changeXKey(event.target.value)}
          >
            {columns.map((column) => (
              <option key={column.name} value={column.name}>
                {column.name}
              </option>
            ))}
          </select>
        </label>

        <label className="space-y-1">
          <span className="text-slate-400 uppercase">Y-Axis / Metric</span>
          <select
            className={SELECT_CLASS}
            value={config.yKey}
            onChange={(event) => changeYKey(event.target.value)}
          >
            <option value={ROW_COUNT}>Row Count</option>
            {numericColumns.map((column) => (
              <option key={column.name} value={column.name}>
                {column.name}
              </option>
            ))}
          </select>
        </label>

        <label className="space-y-1">
          <span className="text-slate-400 uppercase">Aggregation</span>
          <select
            className={SELECT_CLASS}
            value={config.aggregation}
            disabled={useRowCount}
            onChange={(event) => changeAggregation(event.target.value as Aggregation)}
          >
            <option value="count">Count</option>
            <option value="sum">Sum</option>
            <option value="avg">Average</option>
          </select>
        </label>
      </div>

      <div className="h-[360px] w-full">
        {result.points.length === 0 ? (
          <div className="flex h-full items-center justify-center rounded-lg border border-dashed border-slate-200 dark:border-slate-800 px-6 text-center font-mono text-xs text-slate-400">
            {useRowCount
              ? 'No category values available in the sampled rows.'
              : `No numeric values found for "${config.yKey}" in the sampled rows.`}
          </div>
        ) : (
          <ResponsiveContainer width="100%" height="100%">
            {config.chartType === 'bar' ? (
              <BarChart data={result.points} margin={{ top: 8, right: 8, bottom: 24, left: 8 }}>
                <CartesianGrid strokeDasharray="3 3" stroke="#e2e8f0" vertical={false} />
                <XAxis
                  dataKey="name"
                  stroke="#94a3b8"
                  fontSize={11}
                  tickLine={false}
                  tickFormatter={formatTick}
                  interval={0}
                  angle={-25}
                  textAnchor="end"
                  height={56}
                />
                <YAxis
                  stroke="#94a3b8"
                  fontSize={11}
                  tickLine={false}
                  tickFormatter={formatMetric}
                  allowDecimals={false}
                />
                <Tooltip contentStyle={TOOLTIP_STYLE} />
                <Bar dataKey="value" fill="#2563eb" radius={[4, 4, 0, 0]} maxBarSize={48} />
              </BarChart>
            ) : config.chartType === 'line' ? (
              <LineChart data={result.points} margin={{ top: 8, right: 8, bottom: 24, left: 8 }}>
                <CartesianGrid strokeDasharray="3 3" stroke="#e2e8f0" vertical={false} />
                <XAxis
                  dataKey="name"
                  stroke="#94a3b8"
                  fontSize={11}
                  tickLine={false}
                  tickFormatter={formatTick}
                  minTickGap={24}
                />
                <YAxis
                  stroke="#94a3b8"
                  fontSize={11}
                  tickLine={false}
                  tickFormatter={formatMetric}
                />
                <Tooltip contentStyle={TOOLTIP_STYLE} />
                <Line
                  type="monotone"
                  dataKey="value"
                  stroke="#2563eb"
                  strokeWidth={2}
                  dot={false}
                  isAnimationActive={false}
                />
              </LineChart>
            ) : config.chartType === 'area' ? (
              <AreaChart data={result.points} margin={{ top: 8, right: 8, bottom: 24, left: 8 }}>
                <defs>
                  <linearGradient id="visualizeAreaFill" x1="0" y1="0" x2="0" y2="1">
                    <stop offset="5%" stopColor="#2563eb" stopOpacity={0.4} />
                    <stop offset="95%" stopColor="#2563eb" stopOpacity={0} />
                  </linearGradient>
                </defs>
                <CartesianGrid strokeDasharray="3 3" stroke="#e2e8f0" vertical={false} />
                <XAxis
                  dataKey="name"
                  stroke="#94a3b8"
                  fontSize={11}
                  tickLine={false}
                  tickFormatter={formatTick}
                  minTickGap={24}
                />
                <YAxis
                  stroke="#94a3b8"
                  fontSize={11}
                  tickLine={false}
                  tickFormatter={formatMetric}
                />
                <Tooltip contentStyle={TOOLTIP_STYLE} />
                <Area
                  type="monotone"
                  dataKey="value"
                  stroke="#2563eb"
                  strokeWidth={2}
                  fillOpacity={1}
                  fill="url(#visualizeAreaFill)"
                  dot={false}
                  isAnimationActive={false}
                />
              </AreaChart>
            ) : (
              <PieChart margin={{ top: 8, right: 8, bottom: 8, left: 8 }}>
                <Tooltip contentStyle={TOOLTIP_STYLE} />
                <Legend wrapperStyle={{ fontSize: 11 }} />
                <Pie
                  data={result.points}
                  dataKey="value"
                  nameKey="name"
                  cx="50%"
                  cy="50%"
                  innerRadius={70}
                  outerRadius={120}
                  paddingAngle={2}
                  stroke="none"
                  isAnimationActive={false}
                >
                  {result.points.map((point, index) => (
                    <Cell key={point.name} fill={sliceColor(point.name, index)} />
                  ))}
                </Pie>
              </PieChart>
            )}
          </ResponsiveContainer>
        )}
      </div>

      <div className="flex items-center justify-between text-[10px] font-mono text-slate-400 uppercase">
        <span className="flex items-center gap-1">
          <PieIcon className="h-3 w-3" /> Aggregation: {config.aggregation}
        </span>
        <span>
          {result.totalCategories} {result.totalCategories === 1 ? 'category' : 'categories'} ·{' '}
          {result.points.length} {result.points.length === 1 ? 'point' : 'points'}
        </span>
      </div>
    </div>
  );
}
