import React from "react";
import { interpolate, useCurrentFrame, useVideoConfig } from "remotion";
import { finite, springIn, type MotionFeel } from "./motion";

export interface KineticTextProps {
 text: string;
 mode?: "word" | "line";
 delayFrames?: number;
 staggerFrames?: number;
 highlightWords?: string[];
 accentColor?: string;
 feel?: MotionFeel;
 style?: React.CSSProperties;
}

export const KineticText: React.FC<KineticTextProps> = ({
 text,
 mode = "word",
 delayFrames = 0,
 staggerFrames = 3,
 highlightWords = [],
 accentColor = "#FACC15",
 feel = "snappy",
 style,
}) => {
 const frame = useCurrentFrame();
 const { fps, width, height } = useVideoConfig();
 const safeDelay = Math.max(0, finite(delayFrames, 0));
 const safeStagger = Math.max(0, finite(staggerFrames, 3));
 const isPortrait = height > width;
 const highlights = highlightWords.map((w) => w.trim().toLowerCase()).filter(Boolean);

 const units =
 mode === "line"
 ? text.split(/\n+/).filter(Boolean)
 : text.split(/\s+/).filter(Boolean);

 return (
 <div
 aria-label={text}
 style={{
 display: "flex",
 flexWrap: "wrap",
 flexDirection: mode === "line" ? "column" : "row",
 gap: mode === "line" ? 10 : "0.28em",
 fontSize: isPortrait ? 64 : 54,
 fontWeight: 800,
 lineHeight: 1.25,
 letterSpacing: "-0.02em",
 ...style,
 }}
 >
 {units.map((unit, idx) => {
 const p = springIn({ frame, fps, delay: safeDelay + idx * safeStagger, feel });
 const y = interpolate(p, [0, 1], [38, 0], { extrapolateLeft: "clamp", extrapolateRight: "clamp" });
 const clean = unit.toLowerCase().replace(/^[^\p{L}\p{N}%]+|[^\p{L}\p{N}%]+$/gu, "");
 const isHit = highlights.some((h) => h === clean || (clean.length > 2 && h.includes(clean)));
 return (
 <span
 key={`${idx}-${unit}`}
 aria-hidden="true"
 style={{
 display: "inline-block",
 overflow: "hidden",
 paddingBottom: "0.08em",
 }}
 >
 <span
 style={{
 display: "inline-block",
 transform: `translateY(${y}px)`,
 opacity: p,
 color: isHit ? accentColor : undefined,
 }}
 >
 {unit}
 </span>
 </span>
 );
 })}
 </div>
 );
};