package com.example.server.service;

import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Admission estimate for temporary mono PCM and bounded JPEG frames, per JVM. */
@Component
public class MediaWorkspaceBudget {
  private static final long MIB = 1024L * 1024;
  private final long freeFloor;
  private final int maxFrames;
  private long reserved;

  public MediaWorkspaceBudget(
      @Value("${media.temp-free-mib:512}") long freeMiB,
      @Value("${media.max-frames:5000}") int maxFrames) {
    if (maxFrames < 1 || maxFrames > 5000 || freeMiB < 0 || freeMiB > Long.MAX_VALUE / MIB)
      throw new IllegalArgumentException("Invalid media budget");
    this.freeFloor = freeMiB * MIB;
    this.maxFrames = maxFrames;
  }

  public synchronized Lease acquire(long durationMs, long freeBytes) {
    long seconds = Math.ceilDiv(durationMs, 1000L);
    if (seconds < 1 || seconds > Long.MAX_VALUE / 64000L)
      throw new IllegalArgumentException("Invalid duration");
    long audio = seconds * 64000L;
    long available = freeBytes - freeFloor;
    if (available <= reserved
        || available - reserved <= audio
        || available - reserved - audio < MIB) {
      OperationCounter.MEDIA_REJECTIONS.increment();
      throw new IllegalStateException("Insufficient space in the video temporary directory");
    }
    int frames =
        (int)
            Math.min(
                Math.min(maxFrames, 1 + durationMs / 200), (available - reserved - audio) / MIB);
    long bytes = audio + frames * MIB;
    reserved += bytes;
    return new Lease(frames, bytes);
  }

  public final class Lease implements AutoCloseable {
    private final AtomicBoolean closed = new AtomicBoolean();
    private final int frames;
    private final long bytes;

    Lease(int frames, long bytes) {
      this.frames = frames;
      this.bytes = bytes;
    }

    public int frames() {
      return frames;
    }

    @Override
    public void close() {
      synchronized (MediaWorkspaceBudget.this) {
        if (closed.compareAndSet(false, true)) reserved -= bytes;
      }
    }
  }
}
