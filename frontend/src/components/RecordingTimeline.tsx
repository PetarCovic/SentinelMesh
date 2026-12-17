import {
  useCallback,
  useState,
  type FormEvent,
} from "react";

import {
  getCameraRecordingTimeline,
  getRecentRecordingSegments,
} from "../api/sentinelMeshApi";

import { useApiQuery } from "../api/useApiQuery";

import type {
  CameraRecordingTimeline,
  CameraSummary,
  RecordingSegment,
} from "../types";

import RecordingPlayer from "./RecordingPlayer";

const MINUTE_MS = 60_000;
const HOUR_MS = 60 * MINUTE_MS;
const MAX_RANGE_MS = 7 * 24 * HOUR_MS;
const PAGE_SIZE = 25;
const REFRESH_INTERVAL_MS = 10_000;

type HistoryQuery = {
  start: string;
  end: string;
  page: number;
};

type RecordingList =
  | {
      kind: "LATEST";
      segments: RecordingSegment[];
    }
  | {
      kind: "HISTORY";
      timeline: CameraRecordingTimeline;
    };

function defaultQuery(latestRecordingTime: string | null) {
  const latest = latestRecordingTime
    ? Date.parse(latestRecordingTime)
    : Date.now();

  const endMs =
    Math.ceil(latest / MINUTE_MS) * MINUTE_MS;

  return {
    start: new Date(endMs - HOUR_MS).toISOString(),
    end: new Date(endMs).toISOString(),
  };
}

function toLocalInput(iso: string) {
  const date = new Date(iso);

  const localMs =
    date.getTime() -
    date.getTimezoneOffset() * MINUTE_MS;

  return new Date(localMs)
    .toISOString()
    .slice(0, 16);
}

function formatTime(iso: string) {
  return new Date(iso).toLocaleString();
}

export default function RecordingTimeline({
  camera,
}: {
  camera: CameraSummary;
}) {
  const [initialRange] = useState(() =>
    defaultQuery(camera.latestRecordingTime),
  );

  const [startInput, setStartInput] = useState(
    toLocalInput(initialRange.start),
  );

  const [endInput, setEndInput] = useState(
    toLocalInput(initialRange.end),
  );

  const [query, setQuery] =
    useState<HistoryQuery | null>(null);

  const [selected, setSelected] =
    useState<RecordingSegment | null>(null);

  const [rangeError, setRangeError] =
    useState<string | null>(null);

  const request = useCallback(
    async (signal: AbortSignal): Promise<RecordingList> => {
      if (query === null) {
        const segments =
          await getRecentRecordingSegments(
            camera.deviceId,
            signal,
          );

        return {
          kind: "LATEST",
          segments,
        };
      }

      const timeline =
        await getCameraRecordingTimeline(
          camera.deviceId,
          query.start,
          query.end,
          query.page,
          PAGE_SIZE,
          signal,
        );

      return {
        kind: "HISTORY",
        timeline,
      };
    },
    [camera.deviceId, query],
  );

  const {
    data,
    loading,
    error,
    reload,
  } = useApiQuery(
    request,
    query === null ? REFRESH_INTERVAL_MS : 0,
  );

  function searchRecordings(
    event: FormEvent<HTMLFormElement>,
  ) {
    event.preventDefault();

    const startMs = Date.parse(startInput);
    const endMs = Date.parse(endInput);

    if (
      !Number.isFinite(startMs) ||
      !Number.isFinite(endMs)
    ) {
      setRangeError("Enter valid start and end times.");
      return;
    }

    if (endMs <= startMs) {
      setRangeError(
        "The end time must be after the start time.",
      );
      return;
    }

    if (endMs - startMs > MAX_RANGE_MS) {
      setRangeError(
        "The selected range cannot exceed seven days.",
      );
      return;
    }

    setRangeError(null);
    setSelected(null);

    setQuery({
      start: new Date(startMs).toISOString(),
      end: new Date(endMs).toISOString(),
      page: 0,
    });
  }

  function showLatest() {
    setRangeError(null);

    if (query === null) {
      reload();
    } else {
      setQuery(null);
    }
  }

  const timeline =
    data?.kind === "HISTORY"
      ? data.timeline
      : null;

  const page = timeline?.segments;

  const segments =
    data?.kind === "LATEST"
      ? data.segments
      : page?.content ?? [];

  return (
    <section
      className="section"
      aria-labelledby="recording-timeline-heading"
    >
      <div className="section-header">
        <div>
          <h2 id="recording-timeline-heading">
            Recording timeline
          </h2>

          <p>
            {query === null
              ? "Latest recordings · Updates every 10 seconds"
              : "Historical recordings"}
          </p>

          {camera.earliestRecordingTime &&
            camera.latestRecordingTime && (
              <p>
                Available:{" "}
                {formatTime(camera.earliestRecordingTime)}
                {" – "}
                {formatTime(camera.latestRecordingTime)}
              </p>
            )}
        </div>

        <button
          type="button"
          className="refresh-button"
          onClick={showLatest}
        >
          Show latest recordings
        </button>
      </div>

      <form
        className="camera-controls"
        onSubmit={searchRecordings}
      >
        <label>
          Start time

          <input
            type="datetime-local"
            required
            value={startInput}
            onChange={(event) =>
              setStartInput(event.target.value)
            }
          />
        </label>

        <label>
          End time

          <input
            type="datetime-local"
            required
            value={endInput}
            onChange={(event) =>
              setEndInput(event.target.value)
            }
          />
        </label>

        <button
          type="submit"
          className="refresh-button"
        >
          Search recordings
        </button>
      </form>

      {rangeError && (
        <p className="error-banner" role="alert">
          {rangeError}
        </p>
      )}

      {loading && (
        <p className="loading-card" role="status">
          Loading recordings…
        </p>
      )}

      {error && (
        <div className="error-banner">
          <p role="alert">
            Could not load recordings: {error}
          </p>

          <button
            type="button"
            className="refresh-button"
            onClick={reload}
          >
            Retry
          </button>
        </div>
      )}

      {data?.kind === "LATEST" &&
        segments.length === 0 && (
          <p className="loading-card">
            No saved recordings yet. New recordings
            will appear automatically.
          </p>
        )}

      {timeline && page && (
        page.totalElements === 0 ? (
          <p className="loading-card">
            No recordings in this time range.
          </p>
        ) : (
          <RecordingCoverage timeline={timeline} />
        )
      )}

      {selected && (
        <RecordingPlayer
          key={selected.id}
          segment={selected}
        />
      )}

      {segments.length > 0 && (
        <ul className="recording-segments">
          {segments.map((segment) => (
            <li key={segment.id}>
              <button
                type="button"
                className="refresh-button recording-segment"
                aria-pressed={selected?.id === segment.id}
                onClick={() => setSelected(segment)}
              >
                <span>
                  {formatTime(segment.segmentStartTime)}
                  {" – "}
                  {formatTime(segment.segmentEndTime)}
                </span>

                <span>
                  {segment.durationSeconds} s
                </span>
              </button>
            </li>
          ))}
        </ul>
      )}

      {query && page && page.totalPages > 1 && (
        <div
          className="pagination"
          aria-label="Recording pages"
        >
          <button
            type="button"
            className="refresh-button"
            disabled={!page.hasPrevious || loading}
            onClick={() =>
              setQuery({
                ...query,
                page: page.page - 1,
              })
            }
          >
            Previous
          </button>

          <span>
            Page {page.page + 1} of {page.totalPages}
          </span>

          <button
            type="button"
            className="refresh-button"
            disabled={!page.hasNext || loading}
            onClick={() =>
              setQuery({
                ...query,
                page: page.page + 1,
              })
            }
          >
            Next
          </button>
        </div>
      )}
    </section>
  );
}

function RecordingCoverage({
  timeline,
}: {
  timeline: CameraRecordingTimeline;
}) {
  const start = Date.parse(timeline.requestedStart);
  const end = Date.parse(timeline.requestedEnd);

  const durationMs = end - start;

  if (!Number.isFinite(durationMs) || durationMs <= 0) {
    return null;
  }

  const coverage = Math.min(
    100,
    Math.max(
      0,
      (timeline.totalRecordedDurationSeconds * 100_000)
        / durationMs,
    ),
  );

  return (
    <div className="recording-coverage">
      <p>
        {timeline.totalSegmentCount} segments
        {" · "}
        {timeline.totalRecordedDurationSeconds} recorded seconds
        {" · "}
        {coverage.toFixed(1)}% coverage
      </p>

      <div
        role="img"
        aria-label={`${coverage.toFixed(1)}% recording coverage`}
        style={{
          position: "relative",
          height: "14px",
          borderRadius: "6px",
          overflow: "hidden",
          backgroundColor: "#22c55e",
          marginBottom: "12px",
        }}
      >
        {timeline.gaps.map((gap, index) => {
          const gapStart = Math.max(
            start,
            Date.parse(gap.gapStart),
          );

          const gapEnd = Math.min(
            end,
            Date.parse(gap.gapEnd),
          );

          if (gapEnd <= gapStart) {
            return null;
          }

          const left =
            ((gapStart - start) / durationMs) * 100;

          const width =
            ((gapEnd - gapStart) / durationMs) * 100;

          return (
            <span
              key={`${gap.gapStart}-${index}`}
              style={{
                position: "absolute",
                top: 0,
                bottom: 0,
                left: `${left}%`,
                width: `${width}%`,
                backgroundColor: "#64748b",
              }}
            />
          );
        })}
      </div>

      {timeline.gaps.length > 0 && (
        <details>
          <summary>
            Recording gaps ({timeline.gaps.length})
          </summary>

          <ul>
            {timeline.gaps.slice(0, 20).map((gap, index) => (
              <li key={`${gap.gapStart}-${index}`}>
                {formatTime(gap.gapStart)}
                {" – "}
                {formatTime(gap.gapEnd)}
                {" ("}
                {gap.durationSeconds} s)
              </li>
            ))}
          </ul>

          {timeline.gaps.length > 20 && (
            <p>
              Showing the first 20 recording gaps.
            </p>
          )}
        </details>
      )}
    </div>
  );
}