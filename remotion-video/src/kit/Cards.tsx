import React from "react";
import { Img, interpolate, staticFile, useCurrentFrame, useVideoConfig } from "remotion";
import type { Palette } from "../shell/FilmProps";
import { finite, springIn } from "./motion";

export interface LowerThirdProps {
 title: string;
 subtitle?: string;
 accentColor: string;
 surfaceColor: string;
 textColor: string;
 delayFrames?: number;
}

export const LowerThird: React.FC<LowerThirdProps> = ({
 title,
 subtitle,
 accentColor,
 surfaceColor,
 textColor,
 delayFrames = 4,
}) => {
 const frame = useCurrentFrame();
 const { fps } = useVideoConfig();
 const safeDelay = Math.max(0, finite(delayFrames, 4));
 const p = springIn({ frame, fps, delay: safeDelay, feel: "snappy" });
 const tx = interpolate(p, [0, 1], [-40, 0], { extrapolateLeft: "clamp", extrapolateRight: "clamp" });

 return (
 <div
 style={{
 display: "flex",
 alignItems: "stretch",
 gap: 18,
 padding: "18px 26px",
 borderRadius: 18,
 backgroundColor: `${surfaceColor}e6`,
 border: "1px solid rgba(255,255,255,0.12)",
 opacity: p,
 transform: `translateX(${tx}px)`,
 }}
 >
 <div style={{ width: 8, borderRadius: 4, backgroundColor: accentColor, flexShrink: 0 }} />
 <div style={{ display: "flex", flexDirection: "column", gap: 6 }}>
 <div style={{ fontSize: 30, fontWeight: 800, color: textColor, lineHeight: 1.3 }}>{title}</div>
 {subtitle ? (
 <div style={{ fontSize: 22, fontWeight: 500, color: textColor, opacity: 0.78, lineHeight: 1.4 }}>
 {subtitle}
 </div>
 ) : null}
 </div>
 </div>
 );
};

export interface QuoteCardProps {
 text: string;
 author?: string;
 palette: Palette;
 delayFrames?: number;
}

export const QuoteCard: React.FC<QuoteCardProps> = ({
 text,
 author,
 palette,
 delayFrames = 4,
}) => {
 const frame = useCurrentFrame();
 const { fps } = useVideoConfig();
 const safeDelay = Math.max(0, finite(delayFrames, 4));
 const p = springIn({ frame, fps, delay: safeDelay, feel: "editorial" });
 const ty = interpolate(p, [0, 1], [28, 0], { extrapolateLeft: "clamp", extrapolateRight: "clamp" });

 return (
 <div
 style={{
 display: "flex",
 flexDirection: "column",
 gap: 18,
 padding: "32px 36px",
 borderRadius: 24,
 backgroundColor: `${palette.surface}e0`,
 borderLeft: `8px solid ${palette.accent}`,
 opacity: p,
 transform: `translateY(${ty}px)`,
 }}
 >
 <div style={{ fontSize: 38, fontWeight: 700, color: palette.text, lineHeight: 1.45 }}>
 "{text}"
 </div>
 {author ? (
 <div style={{ fontSize: 24, fontWeight: 600, color: palette.accent }}>— {author}</div>
 ) : null}
 </div>
 );
};

export interface LogoRevealProps {
 brandName: string;
 logoAsset?: string;
 cta?: string;
 palette: Palette;
 delayFrames?: number;
}

export const LogoReveal: React.FC<LogoRevealProps> = ({
 brandName,
 logoAsset,
 cta,
 palette,
 delayFrames = 2,
}) => {
 const frame = useCurrentFrame();
 const { fps } = useVideoConfig();
 const safeDelay = Math.max(0, finite(delayFrames, 2));
 const logoP = springIn({ frame, fps, delay: safeDelay, feel: "bold" });
 const ctaP = springIn({ frame, fps, delay: safeDelay + 10, feel: "snappy" });

 return (
 <div
 style={{
 display: "flex",
 flexDirection: "column",
 alignItems: "center",
 justifyContent: "center",
 gap: 32,
 textAlign: "center",
 }}
 >
 <div
 style={{
 display: "flex",
 flexDirection: "column",
 alignItems: "center",
 gap: 20,
 opacity: logoP,
 transform: `scale(${interpolate(logoP, [0, 1], [0.86, 1])})`,
 }}
 >
 {logoAsset ? (
 <Img
 src={staticFile(logoAsset)}
 style={{ width: 132, height: 132, objectFit: "contain", borderRadius: 24 }}
 />
 ) : (
 <div
 style={{
 width: 96,
 height: 96,
 borderRadius: 28,
 background: `linear-gradient(135deg, ${palette.primary}, ${palette.accent})`,
 display: "flex",
 alignItems: "center",
 justifyContent: "center",
 fontSize: 48,
 fontWeight: 900,
 color: palette.bg,
 }}
 >
 {(brandName || "A").slice(0, 1).toUpperCase()}
 </div>
 )}
 <div style={{ fontSize: 64, fontWeight: 900, color: palette.text, lineHeight: 1.2 }}>
 {brandName}
 </div>
 </div>

 {cta ? (
 <div
 style={{
 padding: "22px 44px",
 borderRadius: 999,
 backgroundColor: palette.accent,
 color: palette.bg,
 fontSize: 34,
 fontWeight: 900,
 lineHeight: 1.25,
 opacity: ctaP,
 transform: `translateY(${interpolate(ctaP, [0, 1], [20, 0])}px)`,
 boxShadow: `0 16px 40px ${palette.accent}44`,
 }}
 >
 {cta}
 </div>
 ) : null}
 </div>
 );
};