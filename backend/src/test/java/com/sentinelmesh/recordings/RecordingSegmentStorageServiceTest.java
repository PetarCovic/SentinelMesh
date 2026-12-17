package com.sentinelmesh.recordings;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockMultipartFile;

class RecordingSegmentDimensionsTest
{
    @TempDir
    Path tempDirectory;

    private RecordingSegmentStorageService storageService;
    private RecordingSegmentStorageProperties properties;

    private UUID deviceId;
    private Instant segmentStartTime;
    private Instant segmentEndTime;

    @BeforeEach
    void setUp()
    {
        properties=new RecordingSegmentStorageProperties();

        properties.setStorageRoot(tempDirectory.toString());
        properties.setMaxFileSizeBytes(10_000_000L);
        properties.setAllowedContentTypes(List.of("video/mp4"));
        properties.setMinimumFreeSpaceBytes(0L);

        properties.setDefaultWidth(320);
        properties.setDefaultHeight(240);

        storageService=new RecordingSegmentStorageService(
                properties
                );

        deviceId=UUID.randomUUID();

        segmentStartTime=Instant.parse(
                "2026-12-17T03:40:00Z"
                );

        segmentEndTime=segmentStartTime.plusSeconds(1);
    }

    @Test
    void storesActualVideoDimensions() throws IOException
    {
        StoredRecordingSegmentFile stored=
                storeTestRecording("640x480.mp4");

        assertEquals(640, stored.getWidth());
        assertEquals(480, stored.getHeight());
    }

    @Test
    void storesDifferentVideoResolution() throws IOException
    {
        StoredRecordingSegmentFile stored=
                storeTestRecording("1280x720.mp4");

        assertEquals(1280, stored.getWidth());
        assertEquals(720, stored.getHeight());
    }

    @Test
    void extractsDimensionsFromVideoWithAudio() throws IOException
    {
        StoredRecordingSegmentFile stored=
                storeTestRecording("640x480-audio.mp4");

        assertEquals(640, stored.getWidth());
        assertEquals(480, stored.getHeight());
    }

    @Test
    void usesDefaultsWhenVideoMetadataUnavailable() throws IOException
    {
        StoredRecordingSegmentFile stored=
                storeTestRecording("audio-only.mp4");

        assertEquals(
                properties.getDefaultWidth(),
                stored.getWidth()
                );

        assertEquals(
                properties.getDefaultHeight(),
                stored.getHeight()
                );
    }

    @Test
    void preservesFileWhenMetadataExtractionFails() throws IOException
    {
        byte[] originalBytes={
                1, 2, 3, 4, 5, 6, 7, 8
                };

        MockMultipartFile file=new MockMultipartFile(
                "file",
                "invalid.mp4",
                "video/mp4",
                originalBytes
                );

        StoredRecordingSegmentFile stored=
                storageService.storeRecordingSegmentFile(
                        deviceId,
                        UUID.randomUUID(),
                        segmentStartTime,
                        segmentEndTime,
                        file
                        );

        assertTrue(Files.exists(stored.getStoragePath()));

        assertArrayEquals(
                originalBytes,
                Files.readAllBytes(stored.getStoragePath())
                );

        assertEquals(320, stored.getWidth());
        assertEquals(240, stored.getHeight());
    }

    @Test
    void preservesExistingRecordingMetadata() throws IOException
    {
        byte[] originalBytes=loadRecording("640x480.mp4");

        StoredRecordingSegmentFile stored=
                storeTestRecording("640x480.mp4");

        assertNotNull(stored.getStoredFilename());

        assertTrue(
                stored.getStoredFilename().endsWith(".mp4")
                );

        assertEquals(
                stored.getStoredFilename(),
                stored.getStoragePath().getFileName().toString()
                );

        assertEquals("video/mp4", stored.getContentType());

        assertEquals(
                originalBytes.length,
                stored.getFileSizeBytes()
                );

        assertEquals(1, stored.getDurationSeconds());

        assertTrue(Files.exists(stored.getStoragePath()));

        assertArrayEquals(
                originalBytes,
                Files.readAllBytes(stored.getStoragePath())
                );
    }

    private StoredRecordingSegmentFile storeTestRecording(
            String filename
            ) throws IOException
    {
        byte[] bytes=loadRecording(filename);

        MockMultipartFile file=new MockMultipartFile(
                "file",
                filename,
                "video/mp4",
                bytes
                );

        return storageService.storeRecordingSegmentFile(
                deviceId,
                UUID.randomUUID(),
                segmentStartTime,
                segmentEndTime,
                file
                );
    }

    private byte[] loadRecording(String filename) throws IOException
    {
        ClassPathResource resource=new ClassPathResource(
                "recordings/"+filename
                );

        return resource.getContentAsByteArray();
    }
}