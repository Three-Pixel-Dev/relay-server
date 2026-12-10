import React from "react";
import { noise2D } from "@remotion/noise";
import { AbsoluteFill, useCurrentFrame, useVideoConfig } from "remotion";
import type { Palette } from "../shell/FilmProps";

export interface MotionBackgroundProps {
 palette: Palette;
 variant?: "gradient" | "mesh" | "grid" | "noise";
 seed?: string;
}

export const MotionBackground: React.FC<MotionBackgroundProps> = ({
 palette,
 variant = "mesh",
 seed = "bg",
}) => {
 const frame = useCurrentFrame();
 const { fps } = useVideoConfig();
 const t = frame / Math.max(1, fps);

 const nx1 = noise2D(`${seed}-x1`, t * 0.18, 0) * 18;
 const ny1 = noise2D(`${seed}-y1`, 0, t * 0.18) * 18;
 const nx2 = noise2D(`${seed}-x2`, t * 0.14 + 3.1, 1.2) * 20;
 const ny2 = noise2D(`${seed}-y2`, 1.2, t * 0.14 + 3.1) * 20;

 return (
 <AbsoluteFill
 style={{
 backgroundColor: palette.bg,
 backgroundImage: `radial-gradient(circle at ${28 + nx1}% ${24 + ny1}%, ${palette.primary}44 0%, transparent 56%), radial-gradient(circle at ${74 + nx2}% ${72 + ny2}%, ${palette.accent}2c 0%, transparent 52%)`,
 }}
 >
 {(variant === "grid" || variant === "noise") && (
 <AbsoluteFill
 style={{
 opacity: variant === "grid" ? 0.16 : 0.1,
 backgroundImage:
 "linear-gradient(rgba(255,255,255,0.12) 1px, transparent 1px), linear-gradient(90deg, rgba(255,255,255,0.12) 1px, transparent 1px)",
 backgroundSize: "72px 72px",
 transform: `translate3d(${(t * 10) % 72}px, ${(t * 6) % 72}px, 0)`,
 }}
 />
 )}
 {variant === "gradient" && (
 <AbsoluteFill
 style={{
 background: `linear-gradient(${135 + nx1}deg, ${palette.bg} 0%, ${palette.surface} 55%, ${palette.bg} 100%)`,
 opacity: 0.72,
 }}
 />
 )}
 </AbsoluteFill>
 );
};