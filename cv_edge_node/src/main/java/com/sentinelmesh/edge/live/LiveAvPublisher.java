package com.sentinelmesh.edge.live;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import com.sentinelmesh.edge.audio.AudioSampleBuffer;
import com.sentinelmesh.edge.camera.Frame;
import com.sentinelmesh.edge.media.SnapshotEncoder;

public final class LiveAvPublisher implements AutoCloseable
{
    private static final long WRITE_TIMEOUT =
            TimeUnit.SECONDS.toNanos(5);

    private static final int QUEUE_CAPACITY = 10;

    private final ArrayBlockingQueue<Packet> queue =
            new ArrayBlockingQueue<>(QUEUE_CAPACITY);

    private final SnapshotEncoder encoder =
            new SnapshotEncoder();

    private final String destination;
    private final int fps;
    private final int sampleRate;
    private final int channels;
    private final double gainDb;

    private final ScheduledExecutorService watchdog;

    private volatile boolean closed;
    private volatile Process child;
    private volatile long writingSince;

    private Thread worker;

    public LiveAvPublisher(
            UUID deviceId,
            int fps,
            int sampleRate,
            int channels,
            double gainDb)
    {
        Objects.requireNonNull(deviceId, "deviceId");

        if (fps <= 0)
            throw new IllegalArgumentException(
                    "FPS must be positive");

        if (sampleRate <= 0)
            throw new IllegalArgumentException(
                    "Sample rate must be positive");

        if (channels != 1 && channels != 2)
            throw new IllegalArgumentException(
                    "Channels must be 1 or 2");

        if (!Double.isFinite(gainDb)
                || gainDb < -24
                || gainDb > 24)
        {
            throw new IllegalArgumentException(
                    "Gain must be between -24 and 24 dB");
        }

        String base =
                System.getenv("SENTINEL_LIVE_AV_RTSP_BASE_URL");

        if (base == null || base.isBlank())
            base = "rtsp://127.0.0.1:8554";

        destination =
                base.strip().replaceAll("/+$", "")
                + "/camera/"
                + deviceId;

        URI uri = URI.create(destination);

        if (!"rtsp".equals(uri.getScheme())
                || uri.getHost() == null)
        {
            throw new IllegalArgumentException(
                    "Live destination must be an RTSP URL");
        }

        this.fps = fps;
        this.sampleRate = sampleRate;
        this.channels = channels;
        this.gainDb = gainDb;

        watchdog =
                Executors.newSingleThreadScheduledExecutor(
                        task ->
                        {
                            Thread thread = new Thread(
                                    task,
                                    "sentinelmesh-live-av-watchdog");

                            thread.setDaemon(true);

                            return thread;
                        });
    }

    public synchronized void start()
    {
        if (closed)
            throw new IllegalStateException(
                    "LiveAvPublisher is closed");

        if (worker != null)
            return;

        watchdog.scheduleWithFixedDelay(
                this::checkWrite,
                250,
                250,
                TimeUnit.MILLISECONDS);

        worker = new Thread(
                this::run,
                "sentinelmesh-live-av-publisher");

        worker.setDaemon(true);
        worker.start();
    }

    public synchronized void acceptFrame(
            Frame frame,
            List<AudioSampleBuffer> audio,
            boolean audioRunning)
    {
        if (closed || worker == null)
            return;

        if (frame == null || frame.isEmpty())
            throw new IllegalArgumentException(
                    "Frame cannot be null or empty");

        List<AudioSampleBuffer> chunks =
                List.copyOf(audio);

        Packet packet = new Packet(
                frame.copy(),
                chunks,
                audioRunning);

        while (!queue.offer(packet))
        {
            Packet dropped = queue.poll();

            if (dropped != null)
                dropped.close();
        }
    }

    private void run()
    {
        DataOutputStream output = null;

        Boolean audioEnabled = null;

        try
        {
            while (!closed)
            {
                try (Packet packet = queue.take())
                {
                    if (closed)
                        break;

                    if (child == null
                            || !child.isAlive()
                            || audioEnabled == null
                            || audioEnabled != packet.audioRunning())
                    {
                        killChild();

                        closeOutput(output);
                        output = null;

                        if (closed)
                            break;

                        Process process =
                                launch(packet.audioRunning());

                        child = process;

                        if (closed)
                        {
                            killChild();
                            break;
                        }

                        output = new DataOutputStream(
                                new BufferedOutputStream(
                                        process.getOutputStream()));

                        audioEnabled = packet.audioRunning();
                    }

                    byte[] jpeg =
                            encoder.encodeJpeg(packet.frame());

                    writingSince = System.nanoTime();

                    try
                    {
                        output.writeLong(
                                packet.frame().getCaptureNanos());

                        output.writeInt(jpeg.length);
                        output.write(jpeg);

                        output.writeInt(
                                audioEnabled
                                        ? packet.audio().size()
                                        : 0);

                        if (audioEnabled)
                        {
                            for (AudioSampleBuffer chunk :
                                    packet.audio())
                            {
                                if (chunk.getSampleRate() != sampleRate
                                        || chunk.getChannels() != channels)
                                {
                                    throw new IOException(
                                            "Live audio format changed");
                                }

                                byte[] pcm = chunk.copyPcmBytes();

                                output.writeLong(
                                        chunk.getCaptureStartNanos());

                                output.writeInt(pcm.length);
                                output.write(pcm);
                            }
                        }

                        output.flush();
                    }
                    finally
                    {
                        writingSince = 0;
                    }
                }
                catch (InterruptedException interrupted)
                {
                    Thread.currentThread().interrupt();
                    break;
                }
                catch (Exception failure)
                {
                    killChild();

                    closeOutput(output);

                    output = null;
                    audioEnabled = null;

                    if (!closed)
                    {
                        System.err.println(
                                "Live streaming will reconnect: "
                                + failure.getMessage());

                        Thread.sleep(2_000);
                    }
                }
            }
        }
        catch (InterruptedException interrupted)
        {
            Thread.currentThread().interrupt();
        }
        finally
        {
            killChild();

            closeOutput(output);

            clearQueue();

            watchdog.shutdownNow();
        }
    }

    private Process launch(boolean audioEnabled)
            throws IOException
    {
        String executable =
                System.getProperty("os.name")
                        .startsWith("Windows")
                        ? "java.exe"
                        : "java";

        String java = Path.of(
                System.getProperty("java.home"),
                "bin",
                executable
                ).toString();

        Path classesPath = Path.of("target", "classes").toAbsolutePath().normalize();
        Path dependencyPath = Path.of("target", "dependency").toAbsolutePath().normalize();
        
        String classPath=
        		classesPath.toString()
        		+File.pathSeparator
        		+dependencyPath.toString()
        		+File.separator+'*';
        
        ProcessBuilder builder = new ProcessBuilder(
                java,
                "-cp",
                classPath,
                LiveAvProcess.class.getName(),
                destination,
                Integer.toString(fps),
                Integer.toString(sampleRate),
                Integer.toString(channels),
                Double.toString(gainDb),
                Boolean.toString(audioEnabled));

        builder.redirectOutput(
                ProcessBuilder.Redirect.DISCARD);

        builder.redirectError(
                ProcessBuilder.Redirect.INHERIT);

        return builder.start();
    }

    private void checkWrite()
    {
        long since = writingSince;

        if (since != 0
                && System.nanoTime() - since > WRITE_TIMEOUT)
        {
            killChild();
        }
    }

    private void killChild()
    {
        Process process = child;

        if (process != null && process.isAlive())
            process.destroyForcibly();
    }

    private static void closeOutput(DataOutputStream output)
    {
        if (output == null)
            return;

        try
        {
            output.close();
        }
        catch (IOException ignored)
        {
            // The child process may already have terminated.
        }
    }

    private void clearQueue()
    {
        Packet packet;

        while ((packet = queue.poll()) != null)
            packet.close();
    }

    @Override
    public void close()
    {
        Thread thread;

        synchronized (this)
        {
            if (closed)
                return;

            closed = true;
            thread = worker;
        }

        watchdog.shutdownNow();

        killChild();

        if (thread != null)
            thread.interrupt();

        clearQueue();

        if (thread != null
                && thread != Thread.currentThread())
        {
            try
            {
                thread.join(1_000);
            }
            catch (InterruptedException interrupted)
            {
                Thread.currentThread().interrupt();
            }
        }
    }

    private record Packet(
            Frame frame,
            List<AudioSampleBuffer> audio,
            boolean audioRunning
            ) implements AutoCloseable
    {
        @Override
        public void close()
        {
            frame.close();
        }
    }
}