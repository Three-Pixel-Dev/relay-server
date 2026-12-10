import React from "react";
import { AbsoluteFill, Audio, Img, Sequence, staticFile, useVideoConfig } from "remotion";
import { TransitionSeries, linearTiming, fade, slide, wipe } from "@remotion/transitions";
import type { FilmProps, FilmScene, Palette } from "./FilmProps";
import { MotionBackground } from "../kit/MotionBackground";
import { KineticText } from "../kit/KineticText";
import { Captions } from "../kit/Captions";
import { LowerThird, QuoteCard, LogoReveal } from "../kit/Cards";
import { CountUp } from "../kit/CountUp";
import { BarChart, LineChart } from "../kit/Charts";
import { DiagramReveal } from "../kit/DiagramReveal";
import { enterHoldExit, springIn, finite } from "../kit/motion";

function makeTransition(type: string, durationInFrames = 12) {
  const presentation =
    type === "slide" ? slide({ direction: "from-right" }) : type === "wipe" ? wipe() : fade();
  return { presentation, timing: linearTiming({ durationInFrames }) };
}

const SceneContent: React.FC<{
  scene: FilmScene;
  palette: Palette;
  fontFamily: string;
  cta?: string;
}> = ({ scene, palette, fontFamily, cta }) => {
  if (scene.beat === "cta") {
    return <LogoReveal brandName={cta || "Get started"} palette={palette} />;
  }

  return (
    <AbsoluteFill style={{ padding: "8% 7%", justifyContent: "center", gap: 28 }}>
      {scene.visualUrl && (
        <Img
          src={scene.visualUrl}
          style={{
            position: "absolute",
            top: 0, left: 0, right: 0, bottom: 0,
            width: "100%", height: "100%",
            objectFit: "cover",
            opacity: 0.35,
          }}
        />
      )}

      <KineticText
        text={scene.headline}
        mode="word"
        feel="bold"
        highlightWords={scene.emphasis}
        accentColor={palette.accent}
        style={{ fontFamily, color: palette.text, zIndex: 2 }}
      />

      {scene.bullets.length > 0 && (
        <div style={{ display: "flex", flexDirection: "column", gap: 14, zIndex: 2 }}>
          {scene.bullets.map((b, i) => (
            <LowerThird
              key={i}
              title={b}
              accentColor={palette.accent}
              surfaceColor={palette.surface}
              textColor={palette.text}
              delayFrames={6 + i * 4}
            />
          ))}
        </div>
      )}

      {scene.big_number && (
        <CountUp
          value={scene.big_number.value}
          prefix={scene.big_number.prefix}
          suffix={scene.big_number.suffix}
          label={scene.big_number.label}
          palette={palette}
          delayFrames={8}
        />
      )}

      {scene.chart && (
        <div style={{ zIndex: 2 }}>
          {scene.chart.type === "bar" ? (
            <BarChart
              title={scene.chart.title}
              unit={scene.chart.unit}
              series={scene.chart.series}
              palette={palette}
            />
          ) : (
            <LineChart
              title={scene.chart.title}
              unit={scene.chart.unit}
              series={scene.chart.series}
              palette={palette}
            />
          )}
        </div>
      )}

      {scene.diagram && (
        <DiagramReveal
          title={scene.diagram.title}
          nodes={scene.diagram.nodes}
          edges={scene.diagram.edges}
          palette={palette}
        />
      )}

      {scene.quote && (
        <QuoteCard
          text={scene.quote.text}
          author={scene.quote.author}
          palette={palette}
          delayFrames={6}
        />
      )}
    </AbsoluteFill>
  );
};

export const RelayShell: React.FC<FilmProps> = (props) => {
  const { fps } = useVideoConfig();
  const palette = props.artDirection.palette;
  const fontFamily = props.fonts.family;
  const transitionDur = Math.round(fps * 0.4);

  return (
    <AbsoluteFill style={{ backgroundColor: palette.bg }}>
      <MotionBackground palette={palette} variant="mesh" seed={props.brand.name} />

      <TransitionSeries>
        {props.scenes.map((scene, idx) => {
          const trans = idx < props.scenes.length - 1
            ? makeTransition(idx % 2 === 0 ? "fade" : "slide", transitionDur)
            : undefined;

          return (
            <React.Fragment key={scene.index}>
              <TransitionSeries.Sequence durationInFrames={scene.durationInFrames}>
                <SceneContent
                  scene={scene}
                  palette={palette}
                  fontFamily={fontFamily}
                  cta={props.cta}
                />
              </TransitionSeries.Sequence>
              {trans && (
                <TransitionSeries.Transition {...trans} />
              )}
            </React.Fragment>
          );
        })}
      </TransitionSeries>

      {props.captionsEnabled && props.captions.enabled && props.captions.tokens.length > 0 && (
        <Captions
          tokens={props.captions.tokens}
          scenes={props.scenes}
          fontFamily={fontFamily}
          position={props.captions.position}
          size={props.captions.size}
          styleVariant={props.captions.style}
          textColor={props.captions.textColor}
          accentColor={props.captions.accentColor}
        />
      )}

      {props.audio.voiceAsset && (
        <Audio src={staticFile(props.audio.voiceAsset)} volume={props.audio.voiceVolume} />
      )}
      {props.audio.musicAsset && (
        <Audio src={staticFile(props.audio.musicAsset)} volume={props.audio.musicVolume} />
      )}
    </AbsoluteFill>
  );
};