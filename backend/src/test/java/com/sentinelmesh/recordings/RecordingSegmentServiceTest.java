package com.sentinelmesh.recordings;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import com.sentinelmesh.devices.DeviceRepository;
import com.sentinelmesh.devices.DeviceType;

@ExtendWith(MockitoExtension.class)
class RecordingSegmentServiceTest
{
    @Mock
    private RecordingSegmentRepository recordingSegmentRepository;

    @Mock
    private RecordingSegmentStorageService recordingSegmentStorageService;

    @Mock
    private RecordingSegmentMetadataMapper recordingSegmentMetadataMapper;

    @Mock
    private DeviceRepository deviceRepository;

    @Mock
    private CameraRecordingTimelineAggregate timelineAggregate;

    private RecordingSegmentService recordingSegmentService;

    private UUID deviceId;
    private Instant start;
    private Instant end;

    @BeforeEach
    void setUp()
    {
        recordingSegmentService=new RecordingSegmentService(
                recordingSegmentRepository,
                recordingSegmentStorageService,
                recordingSegmentMetadataMapper,
                deviceRepository
                );

        deviceId=UUID.randomUUID();

        start=Instant.parse("2026-12-17T00:00:00Z");
        end=start.plusSeconds(60);

        when(deviceRepository.findTypeById(deviceId))
                .thenReturn(Optional.of(DeviceType.CAMERA));

        when(recordingSegmentRepository
                .getCameraRecordingTimelineAggregate(deviceId))
                .thenReturn(timelineAggregate);
    }

    @Test
    void getCameraRecordingTimeline_shouldIgnoreGapUnderOneSecond()
    {
        List<RecordingSegment> segments=List.of(
                createSegment(start, start.plusSeconds(30)),
                createSegment(
                        start.plusSeconds(30).plusMillis(999),
                        end
                        )
                );

        CameraRecordingTimelineResponse response=
                getTimeline(segments);

        assertTrue(response.getGaps().isEmpty());
        assertEquals(2, response.getTotalSegmentCount());
        assertEquals(59, response.getTotalRecordedDurationSeconds());
    }

    @Test
    void getCameraRecordingTimeline_shouldIncludeExactlyOneSecondGap()
    {
        List<RecordingSegment> segments=List.of(
                createSegment(start, start.plusSeconds(30)),
                createSegment(start.plusSeconds(31), end)
                );

        CameraRecordingTimelineResponse response=
                getTimeline(segments);

        assertEquals(1, response.getGaps().size());

        CameraRecordingGapResponse gap=response.getGaps().get(0);

        assertEquals(start.plusSeconds(30), gap.getGapStart());
        assertEquals(start.plusSeconds(31), gap.getGapEnd());
        assertEquals(1, gap.getDurationSeconds());

        assertEquals(59, response.getTotalRecordedDurationSeconds());
    }

    @Test
    void getCameraRecordingTimeline_shouldIncludeFiveSecondGap()
    {
        List<RecordingSegment> segments=List.of(
                createSegment(start, start.plusSeconds(30)),
                createSegment(start.plusSeconds(35), end)
                );

        CameraRecordingTimelineResponse response=
                getTimeline(segments);

        assertEquals(1, response.getGaps().size());

        CameraRecordingGapResponse gap=response.getGaps().get(0);

        assertEquals(start.plusSeconds(30), gap.getGapStart());
        assertEquals(start.plusSeconds(35), gap.getGapEnd());
        assertEquals(5, gap.getDurationSeconds());

        assertEquals(55, response.getTotalRecordedDurationSeconds());
    }

    @Test
    void getCameraRecordingTimeline_shouldIgnoreShortLeadingGap()
    {
        List<RecordingSegment> segments=List.of(
                createSegment(start.plusMillis(500), end)
                );

        CameraRecordingTimelineResponse response=
                getTimeline(segments);

        assertTrue(response.getGaps().isEmpty());
        assertEquals(1, response.getTotalSegmentCount());
        assertEquals(59, response.getTotalRecordedDurationSeconds());
    }

    @Test
    void getCameraRecordingTimeline_shouldIgnoreShortTrailingGap()
    {
        List<RecordingSegment> segments=List.of(
                createSegment(start, end.minusMillis(500))
                );

        CameraRecordingTimelineResponse response=
                getTimeline(segments);

        assertTrue(response.getGaps().isEmpty());
        assertEquals(1, response.getTotalSegmentCount());
        assertEquals(59, response.getTotalRecordedDurationSeconds());
    }

    @Test
    void getCameraRecordingTimeline_shouldIgnoreMultipleShortGaps()
    {
        List<RecordingSegment> segments=List.of(
                createSegment(
                        start,
                        start.plusSeconds(10)
                        ),
                createSegment(
                        start.plusSeconds(10).plusMillis(500),
                        start.plusSeconds(20)
                        ),
                createSegment(
                        start.plusSeconds(20).plusMillis(500),
                        start.plusSeconds(30)
                        ),
                createSegment(
                        start.plusSeconds(30).plusMillis(500),
                        end
                        )
                );

        CameraRecordingTimelineResponse response=
                getTimeline(segments);

        assertTrue(response.getGaps().isEmpty());
        assertEquals(4, response.getTotalSegmentCount());

        // 60 seconds - 1.5 seconds = 58.5 seconds
        assertEquals(58, response.getTotalRecordedDurationSeconds());
    }

    @Test
    void getCameraRecordingTimeline_shouldPreserveLegitimateGaps()
    {
        List<RecordingSegment> segments=List.of(
                createSegment(
                        start,
                        start.plusSeconds(10)
                        ),
                createSegment(
                        start.plusSeconds(10).plusMillis(500),
                        start.plusSeconds(20)
                        ),
                createSegment(
                        start.plusSeconds(25),
                        start.plusSeconds(40)
                        ),
                createSegment(
                        start.plusSeconds(40).plusMillis(500),
                        end
                        )
                );

        CameraRecordingTimelineResponse response=
                getTimeline(segments);

        assertEquals(1, response.getGaps().size());

        CameraRecordingGapResponse gap=response.getGaps().get(0);

        assertEquals(start.plusSeconds(20), gap.getGapStart());
        assertEquals(start.plusSeconds(25), gap.getGapEnd());
        assertEquals(5, gap.getDurationSeconds());

        // 60 seconds - 0.5 - 5 - 0.5 = 54 seconds
        assertEquals(54, response.getTotalRecordedDurationSeconds());
    }

    @Test
    void getCameraRecordingTimeline_shouldHandleOverlappingSegments()
    {
        List<RecordingSegment> segments=List.of(
                createSegment(start, start.plusSeconds(35)),
                createSegment(start.plusSeconds(30), end)
                );

        CameraRecordingTimelineResponse response=
                getTimeline(segments);

        assertTrue(response.getGaps().isEmpty());
        assertEquals(2, response.getTotalSegmentCount());

        // Overlapping time must not be counted twice.
        assertEquals(60, response.getTotalRecordedDurationSeconds());
    }

    @Test
    void getCameraRecordingTimeline_shouldHandleContinuousRecording()
    {
        List<RecordingSegment> segments=List.of(
                createSegment(start, start.plusSeconds(20)),
                createSegment(
                        start.plusSeconds(20),
                        start.plusSeconds(40)
                        ),
                createSegment(start.plusSeconds(40), end)
                );

        CameraRecordingTimelineResponse response=
                getTimeline(segments);

        assertTrue(response.getGaps().isEmpty());
        assertEquals(3, response.getTotalSegmentCount());
        assertEquals(60, response.getTotalRecordedDurationSeconds());
    }

    @Test
    void getCameraRecordingTimeline_shouldHandleEmptyTimeline()
    {
        CameraRecordingTimelineResponse response=
                getTimeline(List.of());

        assertEquals(0, response.getTotalSegmentCount());
        assertEquals(0, response.getTotalRecordedDurationSeconds());
        assertEquals(1, response.getGaps().size());

        CameraRecordingGapResponse gap=response.getGaps().get(0);

        assertEquals(start, gap.getGapStart());
        assertEquals(end, gap.getGapEnd());
        assertEquals(60, gap.getDurationSeconds());
    }

    @Test
    void getCameraRecordingTimeline_shouldHandleUnorderedSegments()
    {
        List<RecordingSegment> segments=List.of(
                createSegment(start.plusSeconds(40), end),
                createSegment(start, start.plusSeconds(20)),
                createSegment(
                        start.plusSeconds(20),
                        start.plusSeconds(40)
                        )
                );

        CameraRecordingTimelineResponse response=
                getTimeline(segments);

        assertTrue(response.getGaps().isEmpty());
        assertEquals(3, response.getTotalSegmentCount());
        assertEquals(60, response.getTotalRecordedDurationSeconds());
    }

    @Test
    void getCameraRecordingTimeline_shouldClipSegmentsToRequestedRange()
    {
        List<RecordingSegment> segments=List.of(
                createSegment(
                        start.minusSeconds(30),
                        start.plusSeconds(20)
                        ),
                createSegment(
                        start.plusSeconds(25),
                        end.plusSeconds(30)
                        )
                );

        CameraRecordingTimelineResponse response=
                getTimeline(segments);

        assertEquals(1, response.getGaps().size());

        CameraRecordingGapResponse gap=response.getGaps().get(0);

        assertEquals(start.plusSeconds(20), gap.getGapStart());
        assertEquals(start.plusSeconds(25), gap.getGapEnd());
        assertEquals(5, gap.getDurationSeconds());

        assertEquals(55, response.getTotalRecordedDurationSeconds());
    }

    @Test
    void getCameraRecordingTimeline_shouldIncludeLeadingAndTrailingGaps()
    {
        List<RecordingSegment> segments=List.of(
                createSegment(
                        start.plusSeconds(5),
                        end.minusSeconds(10)
                        )
                );

        CameraRecordingTimelineResponse response=
                getTimeline(segments);

        assertEquals(2, response.getGaps().size());

        CameraRecordingGapResponse leadingGap=
                response.getGaps().get(0);

        CameraRecordingGapResponse trailingGap=
                response.getGaps().get(1);

        assertEquals(start, leadingGap.getGapStart());
        assertEquals(start.plusSeconds(5), leadingGap.getGapEnd());
        assertEquals(5, leadingGap.getDurationSeconds());

        assertEquals(end.minusSeconds(10), trailingGap.getGapStart());
        assertEquals(end, trailingGap.getGapEnd());
        assertEquals(10, trailingGap.getDurationSeconds());

        assertEquals(45, response.getTotalRecordedDurationSeconds());
    }

    private RecordingSegment createSegment(
            Instant segmentStart,
            Instant segmentEnd
            )
    {
        RecordingSegment segment=mock(RecordingSegment.class);

        when(segment.getSegmentStartTime())
                .thenReturn(segmentStart);

        when(segment.getSegmentEndTime())
                .thenReturn(segmentEnd);

        return segment;
    }

    private CameraRecordingTimelineResponse getTimeline(
            List<RecordingSegment> segments
            )
    {
        PageRequest pageRequest=PageRequest.of(0, 25);

        PageImpl<RecordingSegment> segmentPage=
                new PageImpl<>(
                        segments,
                        pageRequest,
                        segments.size()
                        );

        when(recordingSegmentRepository.findOverlappingSegments(
                deviceId,
                start,
                end
                ))
                .thenReturn(segments);

        when(recordingSegmentRepository.findOverlappingSegmentsPage(
                deviceId,
                start,
                end,
                pageRequest
                ))
                .thenReturn(segmentPage);

        for(RecordingSegment segment : segments)
        {
            RecordingSegmentResponse segmentResponse=
                    mock(RecordingSegmentResponse.class);

            when(recordingSegmentMetadataMapper.toResponse(segment))
                    .thenReturn(segmentResponse);
        }

        return recordingSegmentService.getCameraRecordingTimeline(
                deviceId,
                start,
                end,
                0,
                25
                );
    }
}