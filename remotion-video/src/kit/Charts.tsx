import React from "react";
import { interpolate, useCurrentFrame, useVideoConfig } from "remotion";
import type { Palette } from "../shell/FilmProps";
import { finite, springIn } from "./motion";

export interface ChartSeriesPoint {
 label: string;
 value: number;
}

export interface ChartComponentProps {
 title?: string;
 unit?: string;
 series: ChartSeriesPoint[];
 palette: Palette;
 delayFrames?: number;
}

export const BarChart: React.FC<ChartComponentProps> = ({
 title,
 unit = "",
 series,
 palette,
 delayFrames = 0,
}) => {
 const frame = useCurrentFrame();
 const { fps } = useVideoConfig();
 const safeDelay = Math.max(0, finite(delayFrames, 0));
 const maxVal = Math.max(...series.map((s) => s.value), 1);

 return (
 <div style={{ display: "flex", flexDirection: "column", gap: 16, width: "100%" }}>
 {title && (
 <div style={{ fontSize: 28, fontWeight: 700, color: palette.text }}>{title}</div>
 )}
 <div style={{ display: "flex", flexDirection: "column", gap: 12 }}>
 {series.map((point, i) => {
 const p = springIn({ frame, fps, delay: safeDelay + i * 3, feel: "snappy" });
 const widthPct = interpolate(p, [0, 1], [0, (point.value / maxVal) * 100]);
 return (
 <div key={i} style={{ display: "flex", alignItems: "center", gap: 14 }}>
 <div style={{ width: 80, fontSize: 20, fontWeight: 600, color: palette.muted, textAlign: "right" }}>
 {point.label}
 </div>
 <div
 style={{
 flex: 1,
 height: 32,
 backgroundColor: `${palette.surface}80`,
 borderRadius: 8,
 overflow: "hidden",
 }}
 >
 <div
 style={{
 width: `${widthPct}%`,
 height: "100%",
 backgroundColor: palette.primary,
 borderRadius: 8,
 }}
 />
 </div>
 <div style={{ width: 60, fontSize: 22, fontWeight: 800, color: palette.accent }}>
 {point.value}
 {unit}
 </div>
 </div>
 );
 })}
 </div>
 </div>
 );
};

export const LineChart: React.FC<ChartComponentProps> = ({
 title,
 unit = "",
 series,
 palette,
 delayFrames = 0,
}) => {
 const frame = useCurrentFrame();
 const { fps } = useVideoConfig();
 const safeDelay = Math.max(0, finite(delayFrames, 0));
 const maxVal = Math.max(...series.map((s) => s.value), 1);
 const p = springIn({ frame, fps, delay: safeDelay, feel: "editorial" });
 const chartW = 500;
 const chartH = 200;
 const points = series.map((s, i) => {
 const x = (i / Math.max(1, series.length - 1)) * chartW;
 const y = chartH - (s.value / maxVal) * chartH;
 return `${x},${y}`;
 });
 const pathD = `M ${points.join(" L ")}`;
 const visiblePoints = Math.floor(p * points.length);
 const visiblePath = `M ${points.slice(0, Math.max(1, visiblePoints)).join(" L ")}`;

 return (
 <div style={{ display: "flex", flexDirection: "column", gap: 16, width: "100%" }}>
 {title && (
 <div style={{ fontSize: 28, fontWeight: 700, color: palette.text }}>{title}</div>
 )}
 <svg width="100%" viewBox={`0 0 ${chartW} ${chartH}`} style={{ overflow: "visible" }}>
 <polyline fill="none" stroke={`${palette.surface}60`} strokeWidth={2} points={points.join(" ")} />
 <polyline fill="none" stroke={palette.accent} strokeWidth={4} strokeLinecap="round" d={visiblePath} />
 {series.map((s, i) => {
 const x = (i / Math.max(1, series.length - 1)) * chartW;
 const y = chartH - (s.value / maxVal) * chartH;
 const dotP = springIn({ frame, fps, delay: safeDelay + i * 4, feel: "snappy" });
 return (
 <g key={i} opacity={dotP}>
 <circle cx={x} cy={y} r={6} fill={palette.accent} />
 <text x={x} y={chartH + 24} textAnchor="middle" fill={palette.muted} fontSize={16} fontWeight={600}>
 {s.label}
 </text>
 <text x={x} y={y - 14} textAnchor="middle" fill={palette.text} fontSize={18} fontWeight={800}>
 {s.value}
 {unit}
 </text>
 </g>
 );
 })}
 </svg>
 </div>
 );
};