import React from "react";
import { useCurrentFrame, useVideoConfig } from "remotion";
import type { Palette } from "../shell/FilmProps";
import { finite, springIn } from "./motion";

export interface DiagramNode {
 id: string;
 label: string;
 sublabel?: string;
}

export interface DiagramEdge {
 from: string;
 to: string;
}

export interface DiagramRevealProps {
 title?: string;
 nodes: DiagramNode[];
 edges?: DiagramEdge[];
 palette: Palette;
 delayFrames?: number;
}

export const DiagramReveal: React.FC<DiagramRevealProps> = ({
 title,
 nodes,
 edges = [],
 palette,
 delayFrames = 0,
}) => {
 const frame = useCurrentFrame();
 const { fps } = useVideoConfig();
 const safeDelay = Math.max(0, finite(delayFrames, 0));
 const cols = Math.ceil(Math.sqrt(nodes.length));
 const rows = Math.ceil(nodes.length / cols);
 const cellW = 160;
 const cellH = 100;
 const gapX = 40;
 const gapY = 50;
 const svgW = cols * (cellW + gapX);
 const svgH = rows * (cellH + gapY);

 const nodePositions: Record<string, { x: number; y: number }> = {};
 nodes.forEach((n, i) => {
 const col = i % cols;
 const row = Math.floor(i / cols);
 nodePositions[n.id] = {
 x: col * (cellW + gapX) + cellW / 2,
 y: row * (cellH + gapY) + cellH / 2,
 };
 });

 return (
 <div style={{ display: "flex", flexDirection: "column", gap: 16, alignItems: "center" }}>
 {title && (
 <div style={{ fontSize: 28, fontWeight: 700, color: palette.text }}>{title}</div>
 )}
 <svg width="100%" viewBox={`0 0 ${svgW} ${svgH}`} style={{ maxWidth: svgW }}>
 {edges.map((edge, i) => {
 const from = nodePositions[edge.from];
 const to = nodePositions[edge.to];
 if (!from || !to) return null;
 const p = springIn({ frame, fps, delay: safeDelay + 4 + i * 2, feel: "snappy" });
 return (
 <line
 key={`e-${i}`}
 x1={from.x}
 y1={from.y}
 x2={from.x + (to.x - from.x) * p}
 y2={from.y + (to.y - from.y) * p}
 stroke={palette.muted}
 strokeWidth={2}
 opacity={p}
 />
 );
 })}
 {nodes.map((node, i) => {
 const pos = nodePositions[node.id];
 if (!pos) return null;
 const p = springIn({ frame, fps, delay: safeDelay + i * 3, feel: "bold" });
 return (
 <g key={node.id} opacity={p} transform={`translate(${pos.x}, ${pos.y}) scale(${p})`}>
 <rect
 x={-cellW / 2}
 y={-cellH / 2}
 width={cellW}
 height={cellH}
 rx={14}
 fill={palette.surface}
 stroke={palette.primary}
 strokeWidth={2}
 />
 <text
 textAnchor="middle"
 dy={node.sublabel ? "-0.3em" : "0.35em"}
 fill={palette.text}
 fontSize={18}
 fontWeight={800}
 >
 {node.label}
 </text>
 {node.sublabel && (
 <text
 textAnchor="middle"
 dy="1.4em"
 fill={palette.muted}
 fontSize={14}
 fontWeight={500}
 >
 {node.sublabel}
 </text>
 )}
 </g>
 );
 })}
 </svg>
 </div>
 );
};