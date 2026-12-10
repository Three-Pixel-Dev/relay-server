import React from "react";
import { Composition } from "remotion";
import { defaultFilmProps, FilmPropsSchema, type FilmProps } from "./FilmProps";
import { RelayShell } from "./Shell";

export const RelayRemotionRoot: React.FC = () => {
  return (
    <Composition
      id="RelayPromo"
      component={RelayShell}
      schema={FilmPropsSchema}
      defaultProps={defaultFilmProps}
      durationInFrames={defaultFilmProps.totalFrames}
      fps={defaultFilmProps.fps}
      width={defaultFilmProps.width}
      height={defaultFilmProps.height}
      calculateMetadata={({ props }: { props: FilmProps }) => ({
        durationInFrames: Math.max(30, props.totalFrames),
        fps: props.fps,
        width: props.width,
        height: props.height,
      })}
    />
  );
};