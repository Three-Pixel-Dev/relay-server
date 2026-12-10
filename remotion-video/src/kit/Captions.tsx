import React, { useMemo } from "react";
import { useCurrentFrame, useVideoConfig } from "remotion";
import type { FilmScene, WordToken } from "../shell/FilmProps";

export interface CaptionsOverlayProps {
 tokens: WordToken[];
 scenes: FilmScene[];
 fontFamily: string;
 position?: "bottom" | "center" | "top";
 size?: "small" | "medium" | "large";
 styleVariant?: "box" | "outline" | "shadow" | "plain";
 textColor?: string;
 accentColor?: string;
}

interface CaptionPage {
 text: string;
 startMs: number;
 tokens: { text: string; fromMs: number; toMs: number }[];
}

function buildCaptionPages(tokens: WordToken[]): CaptionPage[] {
 if (!tokens || tokens.length === 0) return [];
 const pages: CaptionPage[] = [];
 let currentTokens: { text: string; fromMs: number; toMs: number }[] = [];
 let pageStart = tokens[0].startMs;
 const maxChars = 42;

 for (const tok of tokens) {
 const entry = { text: tok.text, fromMs: tok.startMs, toMs: tok.endMs };
 const currentLen = currentTokens.reduce((sum, t) => sum + t.text.length, 0);
 if (currentLen + tok.text.length > maxChars && currentTokens.length > 0) {
 pages.push({
 text: currentTokens.map((t) => t.text).join(" "),
 startMs: pageStart,
 tokens: [...currentTokens],
 });
 currentTokens = [];
 pageStart = tok.startMs;
 }
 currentTokens.push(entry);
 }
 if (currentTokens.length > 0) {
 pages.push({
 text: currentTokens.map((t) => t.text).join(" "),
 startMs: pageStart,
 tokens: currentTokens,
 });
 }
 return pages;
}

export const Captions: React.FC<CaptionsOverlayProps> = ({
 tokens,
 scenes,
 fontFamily,
 position = "bottom",
 size = "medium",
 styleVariant = "box",
 textColor = "#FFFFFF",
 accentColor = "#FACC15",
}) => {
 const frame = useCurrentFrame();
 const { fps, width, height } = useVideoConfig();
 const currentMs = (frame / Math.max(1, fps)) * 1000;
 const isPortrait = height > width;

 const pages = useMemo(() => buildCaptionPages(tokens), [tokens]);

 const baseSize = isPortrait ? 40 : 34;
 const mult = size === "small" ? 0.85 : size === "large" ? 1.15 : 1.0;
 const fontSize = Math.round(baseSize * mult);

 const verticalStyle: React.CSSProperties =
 position === "top"
 ? { top: isPortrait ? "13%" : "10%" }
 : position === "center"
 ? { top: "50%", transform: "translateY(-50%)" }
 : { bottom: isPortrait ? "12%" : "7%" };

 const boxStyle: React.CSSProperties =
 styleVariant === "box"
 ? {
 backgroundColor: "rgba(11, 16, 32, 0.82)",
 padding: "14px 26px",
 borderRadius: 18,
 border: "1px solid rgba(255,255,255,0.14)",
 }
 : styleVariant === "outline"
 ? {
 WebkitTextStroke: "2px rgba(0,0,0,0.85)",
 textShadow: "0 4px 16px rgba(0,0,0,0.85)",
 }
 : styleVariant === "shadow"
 ? { textShadow: "0 4px 18px rgba(0,0,0,0.9)" }
 : {};

 const activePage = pages.find((p, idx) => {
 const lastTokEnd = p.tokens[p.tokens.length - 1]?.toMs ?? p.startMs + 1500;
 const endMs = pages[idx + 1]?.startMs ?? lastTokEnd + 250;
 return currentMs >= p.startMs && currentMs < endMs;
 });

 let content: React.ReactNode = null;
 if (activePage && activePage.tokens.length > 0) {
 content = activePage.tokens.map((tok, i) => {
 const active = currentMs >= tok.fromMs && currentMs <= tok.toMs + 60;
 const spoken = currentMs > tok.toMs + 60;
 return (
 <span
 key={`${tok.fromMs}-${i}`}
 style={{
 color: active ? accentColor : spoken ? textColor : "rgba(255,255,255,0.68)",
 fontWeight: active ? 900 : 700,
 }}
 >
 {tok.text}
 </span>
 );
 });
 } else if (pages.length === 0) {
 const activeScene = scenes.find(
 (s) => frame >= s.startFrame && frame < s.startFrame + s.durationInFrames
 );
 const captionText = activeScene?.caption?.trim();
 if (!captionText) return null;
 content = <span>{captionText}</span>;
 } else {
 return null;
 }

 return (
 <div
 style={{
 position: "absolute",
 left: "6%",
 right: "6%",
 display: "flex",
 justifyContent: "center",
 zIndex: 32,
 pointerEvents: "none",
 ...verticalStyle,
 }}
 >
 <div
 style={{
 maxWidth: "94%",
 textAlign: "center",
 fontFamily,
 fontSize,
 fontWeight: 700,
 lineHeight: 1.35,
 color: textColor,
 overflowWrap: "anywhere",
 wordBreak: "normal",
 display: "-webkit-box",
 WebkitLineClamp: 2,
 WebkitBoxOrient: "vertical",
 overflow: "hidden",
 ...boxStyle,
 }}
 >
 {content}
 </div>
 </div>
 );
};