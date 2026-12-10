import React from "react";
import { interpolate, useCurrentFrame, useVideoConfig } from "remotion";
import type { Palette } from "../shell/FilmProps";
import { finite, springIn } from "./motion";

export interface CountUpProps {
 value: number;
 prefix?: string;
 suffix?: string;
 label?: string;
 palette: Palette;
 delayFrames?: number;
 decimals?: number;
}

export const CountUp: React.FC<CountUpProps> = ({
 value,
 prefix = "",
 suffix = "",
 label,
 palette,
 delayFrames = 0,
 decimals = 0,
}) => {
 const frame = useCurrentFrame();
 const { fps } = useVideoConfig();
 const safeDelay = Math.max(0, finite(delayFrames, 0));
 const p = springIn({ frame, fps, delay: safeDelay, feel: "bold" });
 const current = interpolate(p, [0, 1], [0, value]);
 const display = decimals > 0 ? current.toFixed(decimals) : Math.round(current).toString();

 return (
 <div style={{ display: "flex", flexDirection: "column", alignItems: "center", gap: 8 }}>
 <div
 style={{
 fontSize: 96,
 fontWeight: 900,
 color: palette.accent,
 lineHeight: 1.1,
 fontVariantNumeric: "tabular-nums",
 }}
 >
 {prefix}
 {display}
 {suffix}
 </div>
 {label && (
 <div style={{ fontSize: 28, fontWeight: 600, color: palette.muted, textAlign: "center" }}>
 {label}
 </div>
 )}
 </div>
 );
};