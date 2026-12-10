import { z } from "zod";

export const WordTokenSchema = z.object({
  text: z.string(),
  startMs: z.number().nonnegative(),
  endMs: z.number().nonnegative(),
});

export const BigNumberSchema = z.object({
  value: z.number(),
  prefix: z.string().optional().default(""),
  suffix: z.string().optional().default(""),
  label: z.string().optional().default(""),
});

export const ChartSeriesPointSchema = z.object({ label: z.string(), value: z.number() });
export const ChartSchema = z.object({
  type: z.enum(["bar", "line"]),
  title: z.string().optional().default(""),
  unit: z.string().optional().default(""),
  series: z.array(ChartSeriesPointSchema).min(2),
});

export const DiagramNodeSchema = z.object({ id: z.string(), label: z.string(), sublabel: z.string().optional() });
export const DiagramEdgeSchema = z.object({ from: z.string(), to: z.string() });
export const DiagramSchema = z.object({
  title: z.string().optional(),
  nodes: z.array(DiagramNodeSchema).min(2),
  edges: z.array(DiagramEdgeSchema).default([]),
});

export const QuoteSchema = z.object({ text: z.string(), author: z.string().optional() });

export const FilmSceneSchema = z.object({
  index: z.number().int().nonnegative(),
  startFrame: z.number().int().nonnegative(),
  durationInFrames: z.number().int().positive(),
  beat: z.enum(["hook", "problem", "stakes", "solution", "how", "payoff", "cta"]),
  headline: z.string(),
  bullets: z.array(z.string()).default([]),
  big_number: BigNumberSchema.nullable().optional(),
  chart: ChartSchema.nullable().optional(),
  diagram: DiagramSchema.nullable().optional(),
  quote: QuoteSchema.nullable().optional(),
  caption: z.string().default(""),
  emphasis: z.array(z.string()).default([]),
  visualUrl: z.string().optional(),
  visualKind: z.enum(["ai_generated", "cover", "page", "solid"]).default("solid"),
});

export const PaletteSchema = z.object({
  bg: z.string().default("#0B1020"),
  surface: z.string().default("#151D36"),
  primary: z.string().default("#6366F1"),
  accent: z.string().default("#FACC15"),
  text: z.string().default("#F8FAFC"),
  muted: z.string().default("#94A3B8"),
});

export const FontFaceAssetSchema = z.object({ family: z.string(), asset: z.string(), weight: z.number().int().default(400) });

export const FilmPropsSchema = z.object({
  width: z.number().int().min(320).max(3840).default(1080),
  height: z.number().int().min(320).max(3840).default(1920),
  fps: z.number().int().min(12).max(60).default(30),
  totalFrames: z.number().int().min(30).default(150),
  aspectRatio: z.enum(["9:16", "4:5", "1:1", "16:9"]).default("9:16"),
  languageMix: z.string().default("English"),
  brand: z.object({
    name: z.string().default("Brand"),
    tagline: z.string().optional().default(""),
    primaryColor: z.string().default("#6366F1"),
    accentColor: z.string().default("#FACC15"),
    logoAsset: z.string().optional(),
  }),
  artDirection: z.object({
    palette: PaletteSchema,
    motionFeel: z.enum(["snappy", "editorial", "playful", "bold", "calm"]).default("snappy"),
    typeScale: z.enum(["compact", "balanced", "display"]).default("balanced"),
  }),
  fonts: z.object({
    family: z.string().default("Inter, system-ui, sans-serif"),
    faces: z.array(FontFaceAssetSchema).default([]),
  }),
  audio: z.object({
    voiceAsset: z.string().optional(),
    musicAsset: z.string().optional(),
    musicVolume: z.number().min(0).max(1).default(0.18),
    voiceVolume: z.number().min(0).max(1.5).default(1.0),
  }).default({ musicVolume: 0.18, voiceVolume: 1.0 }),
  captions: z.object({
    enabled: z.boolean().default(true),
    tokens: z.array(WordTokenSchema).default([]),
    position: z.enum(["bottom", "center", "top"]).default("bottom"),
    size: z.enum(["small", "medium", "large"]).default("medium"),
    style: z.enum(["box", "outline", "shadow", "plain"]).default("box"),
    textColor: z.string().default("#FFFFFF"),
    accentColor: z.string().default("#FACC15"),
  }).default({ enabled: true, tokens: [], position: "bottom", size: "medium", style: "box", textColor: "#FFFFFF", accentColor: "#FACC15" }),
  captionsEnabled: z.boolean().default(true),
  cta: z.string().default("Learn more"),
  scenes: z.array(FilmSceneSchema).min(1),
});

export type WordToken = z.infer<typeof WordTokenSchema>;
export type FilmScene = z.infer<typeof FilmSceneSchema>;
export type Palette = z.infer<typeof PaletteSchema>;
export type FilmProps = z.infer<typeof FilmPropsSchema>;

export const defaultFilmProps: FilmProps = {
  width: 1080, height: 1920, fps: 30, totalFrames: 150, aspectRatio: "9:16", languageMix: "English",
  brand: { name: "Relay", tagline: "AI-Powered Product Publishing", primaryColor: "#6366F1", accentColor: "#FACC15" },
  artDirection: {
    palette: { bg: "#0B1020", surface: "#151D36", primary: "#6366F1", accent: "#FACC15", text: "#F8FAFC", muted: "#94A3B8" },
    motionFeel: "snappy", typeScale: "balanced",
  },
  fonts: { family: "Inter, system-ui, sans-serif", faces: [] },
  audio: { musicVolume: 0.18, voiceVolume: 1.0 },
  captions: { enabled: true, tokens: [], position: "bottom", size: "medium", style: "box", textColor: "#FFFFFF", accentColor: "#FACC15" },
  captionsEnabled: true, cta: "Get started",
  scenes: [
    { index: 0, startFrame: 0, durationInFrames: 55, beat: "hook", headline: "Stop guessing on your next product", bullets: [], big_number: { value: 72, prefix: "", suffix: "%", label: "Time saved" }, chart: null, diagram: null, quote: null, caption: "Stop guessing on your next product launch.", emphasis: ["72%"], visualKind: "solid" },
    { index: 1, startFrame: 55, durationInFrames: 50, beat: "solution", headline: "AI builds it for you", bullets: ["Cover design", "Full manuscript", "Promo videos"], big_number: null, chart: null, diagram: null, quote: null, caption: "From idea to published product in minutes.", emphasis: ["AI"], visualKind: "solid" },
    { index: 2, startFrame: 105, durationInFrames: 45, beat: "cta", headline: "Ready to publish?", bullets: [], big_number: null, chart: null, diagram: null, quote: null, caption: "Start building with Relay today.", emphasis: ["publish"], visualKind: "solid" },
  ],
};