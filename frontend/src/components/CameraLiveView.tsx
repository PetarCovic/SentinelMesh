import { useState } from "react";

import { buildApiUrl } from "../api/sentinelMeshApi";

import type { CameraSummary } from "../types";

const MEDIA_BASE_URL = (
  import.meta.env.VITE_LIVE_AV_BASE_URL ??
  "http://127.0.0.1:8889"
).replace(/\/+$/, "");

type LiveMode = "AUDIO_VIDEO" | "JPEG";

export default function CameraLiveView({
  camera,
}: {
  camera: CameraSummary;
}) {
  const [mode, setMode] =
    useState<LiveMode>("AUDIO_VIDEO");

  const [attempt, setAttempt] = useState(0);

  const deviceId = encodeURIComponent(camera.deviceId);

  const streamUrl =
    `${MEDIA_BASE_URL}/camera/${deviceId}/` +
    "?controls=true" +
    "&autoplay=false" +
    "&muted=false" +
    "&playsInline=true";

  return (
    <section
      className="section"
      aria-labelledby="camera-live-heading"
    >
      <div className="section-header">
        <div>
          <h2 id="camera-live-heading">
            Live view
          </h2>

          <p>
            {mode === "AUDIO_VIDEO"
              ? "Press Play to start the live stream with audio."
              : "JPEG preview is video only."}
          </p>
        </div>
      </div>

      <div
        className="camera-controls"
        role="group"
        aria-label="Live stream controls"
      >
        <button
          type="button"
          className="refresh-button"
          aria-pressed={mode === "AUDIO_VIDEO"}
          onClick={() => setMode("AUDIO_VIDEO")}
        >
          Live with audio
        </button>

        <button
          type="button"
          className="refresh-button"
          aria-pressed={mode === "JPEG"}
          onClick={() => setMode("JPEG")}
        >
          JPEG preview
        </button>

        <button
          type="button"
          className="refresh-button"
          onClick={() =>
            setAttempt((previous) => previous + 1)
          }
        >
          Reconnect
        </button>
      </div>

      {mode === "AUDIO_VIDEO" ? (
        camera.deviceStatus === "ONLINE" ? (
          <iframe
            key={`${camera.deviceId}-${attempt}`}
            className="camera-media"
            title={`Live stream from ${camera.name}`}
            src={streamUrl}
            allow="autoplay; fullscreen; picture-in-picture"
            allowFullScreen
            style={{
              width: "100%",
              aspectRatio: "4 / 3",
              border: 0,
              backgroundColor: "#000",
              display: "block",
              marginTop: "16px",
            }}
          />
        ) : (
          <p className="loading-card" role="status">
            Camera is offline. Check Playback for saved
            recordings.
          </p>
        )
      ) : camera.liveStatus === "LIVE" ? (
        <LiveImage
          key={`${camera.deviceId}-${attempt}`}
          camera={camera}
          attempt={attempt}
        />
      ) : (
        <p className="loading-card" role="status">
          {camera.liveStatus === "STALE"
            ? "Waiting for fresh frames from this camera."
            : "Live preview is unavailable."}
        </p>
      )}
    </section>
  );
}

function LiveImage({
  camera,
  attempt,
}: {
  camera: CameraSummary;
  attempt: number;
}) {
  const [failed, setFailed] = useState(false);

  const url = buildApiUrl(
    `/api/devices/${encodeURIComponent(
      camera.deviceId,
    )}/live?attempt=${attempt}`,
  );

  if (failed) {
    return (
      <p className="error-banner" role="alert">
        Could not load the preview. Try Reconnect.
      </p>
    );
  }

  return (
    <img
      className="camera-media"
      src={url ?? undefined}
      alt={`Live view from ${camera.name}`}
      onError={() => setFailed(true)}
    />
  );
}