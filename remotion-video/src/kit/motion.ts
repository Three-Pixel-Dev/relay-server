import { interpolate, spring, useCurrentFrame } from "remotion";
import type { FilmScene } from "../shell/FilmProps";

export type MotionFeel = "snappy" | "editorial" | "playful" | "bold" | "calm";

const FEEL_CONFIG: Record<MotionFeel, { damping: number; stiffness: number; mass: number }> = {
  snappy: { damping: 18, stiffness: 210, mass: 0.9 },
  editorial: { damping: 24, stiffness: 130, mass: 1.1 },
  playful: { damping: 12, stiffness: 190, mass: 0.85 },
  bold: { damping: 16, stiffness: 240, mass: 1.0 },
  calm: { damping: 28, stiffness: 100, mass: 1.2 },
};

export function finite(n: unknown, fallback: number): number {
  return typeof n === "number" && Number.isFinite(n) ? n : fallback;
}

export function springIn({
  frame,
  fps,
  delay = 0,
  feel = "snappy",
}: {
  frame: number;
  fps: number;
  delay?: number;
  feel?: MotionFeel;
}): number {
  const safeFrame = finite(frame, 0);
  const safeFps = Math.max(1, finite(fps, 30));
  const safeDelay = Math.max(0, finite(delay, 0));
  const local = Math.max(0, safeFrame - safeDelay);
  const val = spring({
    frame: local,
    fps: safeFps,
    config: FEEL_CONFIG[feel] || FEEL_CONFIG.snappy,
  });
  return Math.max(0, Math.min(1, finite(val, 1)));
}

export function enterHoldExit(
  frame: number,
  durationInFrames: number,
  opts?: { enterFrames?: number; exitFrames?: number; sceneDurationInFrames?: number }
): { opacity: number; translateY: number; scale: number } {
  const safeFrame = finite(frame, 0);
  const fallbackDur = finite(opts?.sceneDurationInFrames, 90);
  const rawDur = finite(durationInFrames, fallbackDur);
  const dur = Math.max(12, rawDur > 0 ? rawDur : Math.max(12, fallbackDur));
  const rawEnter = Math.max(1, finite(opts?.enterFrames, 12));
  const rawExit = Math.max(1, finite(opts?.exitFrames, 10));
  const enterF = Math.max(1, Math.min(rawEnter, Math.floor(dur * 0.25)));
  const exitF = Math.max(1, Math.min(rawExit, Math.floor(dur * 0.2)));
  const exitStart = Math.max(enterF + 1, Math.min(dur - 1, dur - exitF));

  const inP = interpolate(safeFrame, [0, enterF], [0, 1], {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });
  const outP = interpolate(safeFrame, [exitStart, dur], [1, 0], {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });

  const opacity = Math.max(0, Math.min(1, Math.min(inP, outP)));
  const translateY = interpolate(inP, [0, 1], [24, 0], {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });
  const scale = interpolate(inP, [0, 1], [0.96, 1], {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });
  return { opacity, translateY, scale };
}

export function useSceneTiming(sceneIndex: number, scenes: FilmScene[]) {
  const frame = useCurrentFrame();
  const scene = scenes.find((s) => s.index === sceneIndex) || scenes[sceneIndex] || scenes[0];
  const start = scene ? Math.max(0, finite(scene.startFrame, 0)) : 0;
  const dur = scene ? Math.max(1, finite(scene.durationInFrames, 30)) : 30;
  const localFrame = frame - start;
  const progress = Math.max(0, Math.min(1, localFrame / Math.max(1, dur - 1)));
  const isActive = localFrame >= 0 && localFrame < dur;
  return { localFrame, durationInFrames: dur, progress, isActive, scene };
}