package com.sentinelmesh.edge.live;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

import org.bytedeco.ffmpeg.global.avcodec;
import org.bytedeco.ffmpeg.global.avutil;
import org.bytedeco.javacpp.BytePointer;
import org.bytedeco.javacv.FFmpegFrameRecorder;
import org.bytedeco.javacv.OpenCVFrameConverter;
import org.bytedeco.opencv.opencv_core.Mat;

import com.sentinelmesh.edge.timing.MediaTiming;

import static org.bytedeco.opencv.global.opencv_core.CV_8UC1;
import static org.bytedeco.opencv.global.opencv_imgcodecs.IMREAD_COLOR;
import static org.bytedeco.opencv.global.opencv_imgcodecs.imdecode;

public final class LiveAvProcess
{
    private static final int MAX_JPEG_BYTES =
            8 * 1024 * 1024;

    private static final int MAX_PCM_BYTES =
            4 * 1024 * 1024;

    private static final int MAX_AUDIO_CHUNKS = 100;

    private LiveAvProcess()
    {
    }

    public static void main(String[] args) throws Exception
    {
        if (args.length != 6)
        {
            throw new IllegalArgumentException(
                    "Expected destination, fps, sample rate, "
                    + "channels, gain and audioEnabled");
        }

        avutil.av_log_set_level(avutil.AV_LOG_ERROR);

        try (
                DataInputStream input =
                        new DataInputStream(
                                new BufferedInputStream(System.in));

                Writer writer = new Writer(args)
            )
        {
            while (true)
            {
                long captureNanos;

                try
                {
                    captureNanos = input.readLong();
                }
                catch (EOFException end)
                {
                    break;
                }

                byte[] jpeg = readBytes(
                        input,
                        MAX_JPEG_BYTES);

                try (
                        BytePointer pointer =
                                new BytePointer(jpeg);

                        Mat encoded =
                                new Mat(
                                        1,
                                        jpeg.length,
                                        CV_8UC1,
                                        pointer);

                        Mat image =
                                imdecode(encoded, IMREAD_COLOR)
                    )
                {
                    if (image.empty())
                        throw new IOException(
                                "Unable to decode live frame");

                    writer.video(image, captureNanos);
                }

                int audioCount = input.readInt();

                if (audioCount < 0
                        || audioCount > MAX_AUDIO_CHUNKS)
                {
                    throw new IOException(
                            "Invalid live audio chunk count");
                }

                for (int i = 0; i < audioCount; i++)
                {
                    long startNanos = input.readLong();

                    byte[] pcm = readBytes(
                            input,
                            MAX_PCM_BYTES);

                    writer.audio(pcm, startNanos);
                }
            }
        }
    }

    private static byte[] readBytes(
            DataInputStream input,
            int maximum)
            throws IOException
    {
        int length = input.readInt();

        if (length <= 0 || length > maximum)
            throw new IOException(
                    "Invalid live packet size: " + length);

        byte[] bytes = new byte[length];

        input.readFully(bytes);

        return bytes;
    }

    private static final class Writer
            implements AutoCloseable
    {
        private static final int SILENCE_BLOCK_FRAMES = 960;

        private final String destination;

        private final double fps;
        private final int sampleRate;
        private final int channels;
        private final double gainMultiplier;
        private final boolean audioEnabled;

        private final OpenCVFrameConverter.ToMat converter =
                new OpenCVFrameConverter.ToMat();

        private FFmpegFrameRecorder recorder;

        private long originNanos;

        private int width;
        private int height;

        private long lastVideoTick = -1;
        private long nextAudioFrame = 0;

        private boolean started;

        private Writer(String[] args)
        {
            destination = args[0];

            fps = Double.parseDouble(args[1]);

            sampleRate = Integer.parseInt(args[2]);

            channels = Integer.parseInt(args[3]);

            double gainDb = Double.parseDouble(args[4]);

            gainMultiplier = Math.pow(
                    10.0,
                    gainDb / 20.0);

            audioEnabled = Boolean.parseBoolean(args[5]);
        }

        private void open(
                Mat image,
                long captureNanos)
                throws Exception
        {
            originNanos = captureNanos;

            width = image.cols();
            height = image.rows();

            recorder = new FFmpegFrameRecorder(
                    destination,
                    width,
                    height,
                    audioEnabled ? channels : 0);

            recorder.setFormat("rtsp");

            recorder.setOption(
                    "rtsp_transport",
                    "tcp");

            recorder.setOption(
                    "rw_timeout",
                    "2000000");

            recorder.setFrameRate(fps);

            recorder.setVideoCodec(
                    avcodec.AV_CODEC_ID_H264);

            recorder.setPixelFormat(
                    avutil.AV_PIX_FMT_YUV420P);

            recorder.setVideoBitrate(800_000);

            recorder.setGopSize(
                    Math.max(1, (int) Math.round(fps / 2.0)));

            recorder.setMaxBFrames(0);

            recorder.setInterleaved(false);

            if (audioEnabled)
            {
                recorder.setAudioCodecName("libopus");

                recorder.setSampleRate(48_000);

                recorder.setAudioBitrate(
                        64_000 * channels);
            }

            recorder.start();

            started = true;

            System.err.println(
                    "Live stream started. Audio enabled: "
                    + audioEnabled);
        }

        private void video(
                Mat image,
                long captureNanos)
                throws Exception
        {
            if (recorder == null)
                open(image, captureNanos);

            if (image.cols() != width
                    || image.rows() != height)
            {
                throw new IOException(
                        "Live frame dimensions changed");
            }

            long tick = MediaTiming.videoTick(
                    captureNanos,
                    originNanos,
                    fps);

            if (tick <= lastVideoTick)
                return;

            recorder.setFrameNumber(
                    Math.toIntExact(tick));

            recorder.record(
                    converter.convert(image));

            lastVideoTick = tick;
        }

        private void audio(
                byte[] pcm,
                long captureNanos)
                throws Exception
        {
            if (!audioEnabled)
                return;

            int bytesPerFrame = channels * Short.BYTES;

            if (pcm.length % bytesPerFrame != 0)
                throw new IOException(
                        "Incomplete PCM audio frame");

            int frameCount = pcm.length / bytesPerFrame;

            long startFrame = MediaTiming.audioFrameAt(
                    captureNanos,
                    originNanos,
                    sampleRate);

            if (Math.addExact(startFrame, frameCount)
                    <= nextAudioFrame)
            {
                return;
            }

            int skippedFrames = 0;

            if (startFrame < nextAudioFrame)
            {
                skippedFrames = Math.toIntExact(
                        nextAudioFrame - startFrame);

                startFrame = nextAudioFrame;
            }

            long gap = startFrame - nextAudioFrame;            
            
            if (gap > sampleRate*5L)
            {
                throw new IOException(
                        "Live audio gap requires reconnect");
            }

            writeSilence(gap);

            int remainingFrames =
                    frameCount - skippedFrames;

            if (remainingFrames <= 0)
                return;

            short[] values =
                    new short[remainingFrames * channels];

            ByteBuffer.wrap(
                    pcm,
                    skippedFrames * bytesPerFrame,
                    values.length * Short.BYTES)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .asShortBuffer()
                    .get(values);

            if (gainMultiplier != 1.0)
            {
                for (int i = 0; i < values.length; i++)
                {
                    long amplified = Math.round(
                            values[i] * gainMultiplier);

                    values[i] = (short) Math.max(
                            Short.MIN_VALUE,
                            Math.min(
                                    Short.MAX_VALUE,
                                    amplified));
                }
            }

            writeSamples(values);
        }

        private void writeSilence(long frames)
                throws Exception
        {
            while (frames > 0)
            {
                int block = (int) Math.min(
                        frames,
                        SILENCE_BLOCK_FRAMES);

                short[] silence =
                        new short[block * channels];

                writeSamples(silence);

                frames -= block;
            }
        }

        private void writeSamples(short[] samples)
                throws Exception
        {
            recorder.recordSamples(
                    sampleRate,
                    channels,
                    ShortBuffer.wrap(samples));

            nextAudioFrame += samples.length / channels;
        }

        @Override
        public void close() throws Exception
        {
            try (converter)
            {
                if (recorder != null)
                {
                    try
                    {
                        if (started)
                            recorder.stop();
                    }
                    finally
                    {
                        recorder.release();
                    }
                }
            }
        }
    }
}