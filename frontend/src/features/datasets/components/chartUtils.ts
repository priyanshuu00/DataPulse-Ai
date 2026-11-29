import { ColumnMetadata } from '../../../types/dataset';

export type ChartType = 'bar' | 'line' | 'area' | 'pie';
export type Aggregation = 'count' | 'sum' | 'avg';

/** Sentinel Y-axis option: aggregate row counts instead of a numeric column. */
export const ROW_COUNT = '__row_count__';
export const MAX_BAR_CATEGORIES = 15;
export const MAX_PIE_SLICES = 8;
export const MAX_LINE_POINTS = 150;

const NUMERIC_TYPES = new Set([
  'INTEGER',
  'DOUBLE',
  'FLOAT',
  'LONG',
  'DECIMAL',
  'NUMBER',
  'BIGINT',
  'SMALLINT',
]);
const TEMPORAL_TYPES = new Set(['TIMESTAMP', 'DATE', 'DATETIME', 'TIMESTAMPTZ']);
const CATEGORY_TYPES = new Set(['STRING', 'BOOLEAN', 'TEXT', 'VARCHAR', 'CHAR']);

export interface ChartConfig {
  chartType: ChartType;
  xKey: string;
  yKey: string;
  aggregation: Aggregation;
}

export interface ChartPreset extends ChartConfig {
  id: string;
  label: string;
}

export interface ChartPoint {
  name: string;
  value: number;
}

export interface ChartResult {
  points: ChartPoint[];
  /** Top-N grouping collapsed the tail into "Other". */
  truncated: boolean;
  /** Line/area points were evenly downsampled. */
  downsampled: boolean;
  totalCategories: number;
}

export function normalizeType(dataType?: string | null): string {
  return (dataType || '').toUpperCase();
}

export function isNumericColumn(column: ColumnMetadata): boolean {
  return NUMERIC_TYPES.has(normalizeType(column.dataType));
}

export function isTemporalColumn(column: ColumnMetadata): boolean {
  return TEMPORAL_TYPES.has(normalizeType(column.dataType));
}

export function isCategoryColumn(column: ColumnMetadata): boolean {
  return CATEGORY_TYPES.has(normalizeType(column.dataType));
}

/** CSV preview rows arrive as raw strings, so numeric coercion is mandatory. */
export function toNumber(value: unknown): number | null {
  if (value === null || value === undefined || value === '') return null;
  const num = typeof value === 'number' ? value : Number(String(value).trim());
  return Number.isFinite(num) ? num : null;
}

function categoryLabel(value: unknown): string {
  if (value === null || value === undefined || value === '') return '(null)';
  if (typeof value === 'object') return JSON.stringify(value);
  return String(value);
}

function toTime(value: unknown): number | null {
  if (value === null || value === undefined) return null;
  const time = new Date(String(value)).getTime();
  return Number.isNaN(time) ? null : time;
}

interface Bucket {
  sum: number;
  count: number;
  order: number;
  time: number | null;
}

function bucketValue(bucket: Bucket, aggregation: Aggregation, useCount: boolean): number {
  if (useCount) return bucket.count;
  if (aggregation === 'avg') return bucket.count > 0 ? bucket.sum / bucket.count : 0;
  return bucket.sum;
}

function distinctValues(rows: Record<string, unknown>[], key: string, cap = 50): number {
  const seen = new Set<string>();
  for (const row of rows) {
    seen.add(categoryLabel(row[key]));
    if (seen.size > cap) break;
  }
  return seen.size;
}

/**
 * Groups sampled rows by the X-axis column and applies the aggregation.
 * Bar caps at 15 categories, pie at 8 (tail -> "Other"); line/area cap at 150 points.
 */
export function buildChartData(
  rows: Record<string, unknown>[],
  config: ChartConfig,
  columns: ColumnMetadata[]
): ChartResult {
  const typeByColumn = new Map(columns.map((col) => [col.name, normalizeType(col.dataType)]));
  const temporalX = TEMPORAL_TYPES.has(typeByColumn.get(config.xKey) || '');
  const useCount = config.aggregation === 'count' || !config.yKey || config.yKey === ROW_COUNT;

  const buckets = new Map<string, Bucket>();
  rows.forEach((row, index) => {
    const name = categoryLabel(row[config.xKey]);
    let bucket = buckets.get(name);
    if (!bucket) {
      bucket = { sum: 0, count: 0, order: index, time: temporalX ? toTime(row[config.xKey]) : null };
      buckets.set(name, bucket);
    }
    if (useCount) {
      bucket.count += 1;
      return;
    }
    const value = toNumber(row[config.yKey]);
    if (value === null) return;
    bucket.sum += value;
    bucket.count += 1;
  });

  const entries = Array.from(buckets, ([name, bucket]) => ({ name, ...bucket })).filter(
    (entry) => entry.count > 0
  );
  const valueOf = (entry: (typeof entries)[number]) =>
    bucketValue(entry, config.aggregation, useCount);

  if (config.chartType === 'bar' || config.chartType === 'pie') {
    const cap = config.chartType === 'pie' ? MAX_PIE_SLICES : MAX_BAR_CATEGORIES;
    const sorted = [...entries].sort((a, b) => valueOf(b) - valueOf(a));
    const truncated = sorted.length > cap;
    const kept = truncated ? sorted.slice(0, cap) : sorted;
    const points: ChartPoint[] = kept.map((entry) => ({ name: entry.name, value: valueOf(entry) }));

    if (truncated) {
      const rest = sorted.slice(cap);
      const restSum = rest.reduce((sum, entry) => sum + entry.sum, 0);
      const restCount = rest.reduce((sum, entry) => sum + entry.count, 0);
      const otherValue =
        !useCount && config.aggregation === 'avg'
          ? restCount > 0
            ? restSum / restCount
            : 0
          : rest.reduce((sum, entry) => sum + valueOf(entry), 0);
      points.push({ name: 'Other', value: otherValue });
    }

    return {
      points: config.chartType === 'pie' ? points.filter((point) => point.value > 0) : points,
      truncated,
      downsampled: false,
      totalCategories: entries.length,
    };
  }

  const ordered = temporalX
    ? [...entries].sort((a, b) => (a.time ?? 0) - (b.time ?? 0) || a.order - b.order)
    : [...entries].sort((a, b) => a.order - b.order);

  let selected = ordered;
  if (ordered.length > MAX_LINE_POINTS) {
    const step = Math.ceil(ordered.length / MAX_LINE_POINTS);
    selected = ordered.filter((_, index) => index % step === 0);
    const last = ordered[ordered.length - 1];
    if (selected[selected.length - 1] !== last) {
      if (selected.length >= MAX_LINE_POINTS) selected[selected.length - 1] = last;
      else selected.push(last);
    }
  }

  return {
    points: selected.map((entry) => ({ name: entry.name, value: valueOf(entry) })),
    truncated: false,
    downsampled: ordered.length > MAX_LINE_POINTS,
    totalCategories: entries.length,
  };
}

/** Zero-click chart suggestions, best fit first. */
export function detectPresets(
  columns: ColumnMetadata[],
  rows: Record<string, unknown>[]
): ChartPreset[] {
  const presets: ChartPreset[] = [];
  const numeric = columns.filter(isNumericColumn);
  const temporal = columns.find(isTemporalColumn);
  const categories = columns.filter(isCategoryColumn);

  if (temporal && numeric.length > 0) {
    presets.push({
      id: 'trend',
      label: `Trend · ${numeric[0].name} over ${temporal.name}`,
      chartType: 'area',
      xKey: temporal.name,
      yKey: numeric[0].name,
      aggregation: 'avg',
    });
  }

  const barCategory = categories.find((col) => distinctValues(rows, col.name) > 1) || categories[0];
  if (barCategory && numeric.length > 0) {
    presets.push({
      id: 'compare',
      label: `Compare · ${numeric[0].name} by ${barCategory.name}`,
      chartType: 'bar',
      xKey: barCategory.name,
      yKey: numeric[0].name,
      aggregation: 'sum',
    });
  }

  const distribution = categories
    .map((column) => ({ column, distinct: distinctValues(rows, column.name) }))
    .filter((candidate) => candidate.distinct > 1 && candidate.distinct <= 12)
    .sort((a, b) => a.distinct - b.distinct)[0];
  if (distribution) {
    presets.push({
      id: 'distribution',
      label: `Distribution · ${distribution.column.name}`,
      chartType: 'pie',
      xKey: distribution.column.name,
      yKey: ROW_COUNT,
      aggregation: 'count',
    });
  }

  return presets.slice(0, 3);
}

export function defaultChartConfig(
  columns: ColumnMetadata[],
  rows: Record<string, unknown>[]
): ChartConfig {
  const [first] = detectPresets(columns, rows);
  if (first) {
    return {
      chartType: first.chartType,
      xKey: first.xKey,
      yKey: first.yKey,
      aggregation: first.aggregation,
    };
  }
  const numeric = columns.filter(isNumericColumn);
  const category = columns.find(isCategoryColumn);
  return {
    chartType: 'bar',
    xKey: (category || columns[0])?.name || '',
    yKey: numeric[0]?.name || ROW_COUNT,
    aggregation: numeric.length > 0 ? 'sum' : 'count',
  };
}

export function sameConfig(a: ChartConfig, b: ChartConfig): boolean {
  return (
    a.chartType === b.chartType &&
    a.xKey === b.xKey &&
    a.yKey === b.yKey &&
    a.aggregation === b.aggregation
  );
}
