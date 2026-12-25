package com.cocos.game;

import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.SystemClock;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;

/**
 * Worker-confined, synchronous video-only decoder (API 21+, color metadata API 24+).
 * The owner serializes construction, calls and close on its dedicated worker.
 * No Surface, audio, clock, rendering, looping policy or JNI ownership lives here.
 */
public final class Rm64VideoDecoder implements AutoCloseable {
    private static final int CACHE_BYTES = 24 * 1024 * 1024;
    private static final int MAX_FRAME_BYTES = 8 * 1024 * 1024;
    private static final int MAX_FRAMES = 16;
    private static final long REVERSE_WINDOW_US = 1_000_000L;
    private static final long OUTPUT_TIMEOUT_MS = 3_000L;
    private static final long REQUEST_TIMEOUT_MS = 15_000L;

    /** Immutable pixels remain valid after cache eviction, seek, and decoder close. */
    public static final class Frame {
        public final long ptsUs;
        public final int width;
        public final int height;
        public final int rotationDegrees;
        /** MediaFormat color enums; 0 means unspecified, not an inferred colorspace. */
        public final int colorStandard;
        public final int colorRange;
        public final int colorTransfer;
        private final ByteBuffer pixels;

        private Frame(long ptsUs, int width, int height, int rotationDegrees,
                int colorStandard, int colorRange, int colorTransfer, ByteBuffer pixels) {
            this.ptsUs = ptsUs;
            this.width = width;
            this.height = height;
            this.rotationDegrees = rotationDegrees;
            this.colorStandard = colorStandard;
            this.colorRange = colorRange;
            this.colorTransfer = colorTransfer;
            this.pixels = pixels;
        }

        Rm64VideoPixels displayPixels() {
            return Rm64VideoPixels.convert(pixels.array(), width, height, colorStandard, colorRange, rotationDegrees);
        }
    }

    private MediaExtractor extractor;
    private MediaCodec codec;
    private MediaFormat trackFormat;
    private MediaFormat outputFormat;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private final ArrayDeque<Frame> cache = new ArrayDeque<>();
    private Frame lookahead;
    private int retainedBytes;
    private long durationUs = -1;
    private int rotationDegrees;
    private long seeks;
    private long lastTargetUs;
    private boolean requested;
    private boolean inputEnded;
    private boolean outputEnded;
    private boolean closed;

    public Rm64VideoDecoder(File file) throws IOException {
        try {
            extractor = new MediaExtractor();
            try (FileInputStream stream = new FileInputStream(file)) {
                extractor.setDataSource(stream.getFD());
            }
            for (int index = 0; index < extractor.getTrackCount(); index++) {
                MediaFormat format = extractor.getTrackFormat(index);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    trackFormat = format;
                    extractor.selectTrack(index);
                    break;
                }
            }
            if (trackFormat == null) {
                throw new IOException("No video track: " + file);
            }
            if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) {
                durationUs = trackFormat.getLong(MediaFormat.KEY_DURATION);
            }
            String mime = trackFormat.getString(MediaFormat.KEY_MIME);
            trackFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            // Buffer-mode output is unrotated; preserve the track's rotation on Frame.
            rotationDegrees = integer(trackFormat, "rotation-degrees", 0);
            trackFormat.setInteger("rotation-degrees", 0);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(trackFormat, null, null, 0);
            codec.start();
            outputFormat = trackFormat;
        } catch (IOException | RuntimeException error) {
            IOException failure = new IOException("Cannot open video decoder", error);
            closeAfterFailure(failure);
            throw failure;
        }
    }

    /** Container duration, or -1 if absent. Does not clamp frame requests. */
    public long durationUs() {
        return durationUs;
    }

    public long seekCount() {
        return seeks;
    }

    /**
     * Returns the latest frame with actual output PTS <= targetUs, or null before
     * the first frame. After EOS holds the last frame. Set discontinuity for explicit
     * seeks/loop wraps. Continuous forward playback never seeks. Reverse requests
     * reuse the covered cache, otherwise refill forward from a preceding sync sample.
     * On IOException resources are closed; the owner may choose its background fallback.
     */
    public Frame frameAt(long targetUs, boolean discontinuity) throws IOException {
        if (closed) {
            throw new IOException("Video decoder is closed");
        }
        try {
            boolean reverse = requested && targetUs < lastTargetUs;
            if (discontinuity || (reverse && !covered(targetUs))) {
                long startUs = reverse ? Math.max(0, targetUs <= REVERSE_WINDOW_US
                        ? 0 : targetUs - REVERSE_WINDOW_US) : Math.max(0, targetUs);
                seek(startUs);
            }
            requested = true;
            lastTargetUs = targetUs;
            if (covered(targetUs)) {
                return cachedFloor(targetUs);
            }
            long deadline = SystemClock.elapsedRealtime() + REQUEST_TIMEOUT_MS;
            if (lookahead == null && !outputEnded) {
                lookahead = nextFrame(deadline);
            }
            while (lookahead != null && lookahead.ptsUs <= targetUs) {
                cache.addLast(lookahead);
                lookahead = null;
                lookahead = nextFrame(deadline);
            }
            return cachedFloor(targetUs);
        } catch (IOException | RuntimeException error) {
            IOException failure = new IOException("Video decode failed at " + targetUs + " us", error);
            closeAfterFailure(failure);
            throw failure;
        }
    }

    private boolean covered(long targetUs) {
        return !cache.isEmpty() && targetUs >= cache.peekFirst().ptsUs
                && (lookahead != null ? targetUs < lookahead.ptsUs : outputEnded);
    }

    private Frame cachedFloor(long targetUs) {
        Frame result = null;
        for (Frame frame : cache) {
            if (frame.ptsUs > targetUs) {
                break;
            }
            result = frame;
        }
        return result;
    }

    private void seek(long targetUs) {
        extractor.seekTo(targetUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        seeks++;
        // Preserve the codec configuration buffers before the first decode.
        if (requested) codec.flush();
        cache.clear();
        lookahead = null;
        retainedBytes = 0;
        inputEnded = false;
        outputEnded = false;
    }

    private Frame nextFrame(long requestDeadline) throws IOException {
        long deadline = Math.min(requestDeadline,
                SystemClock.elapsedRealtime() + OUTPUT_TIMEOUT_MS);
        while (!outputEnded) {
            if (SystemClock.elapsedRealtime() >= deadline) {
                throw new IOException("Timed out waiting for video output");
            }
            if (!inputEnded) {
                int input = codec.dequeueInputBuffer(0);
                if (input >= 0) {
                    ByteBuffer buffer = codec.getInputBuffer(input);
                    if (buffer == null) {
                        throw new IOException("Decoder returned no input buffer");
                    }
                    buffer.clear();
                    int size = extractor.readSampleData(buffer, 0);
                    if (size < 0) {
                        codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inputEnded = true;
                    } else {
                        codec.queueInputBuffer(input, 0, size, extractor.getSampleTime(), 0);
                        extractor.advance();
                    }
                }
            }
            int output = codec.dequeueOutputBuffer(info, 10_000);
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                outputFormat = codec.getOutputFormat();
            } else if (output >= 0) {
                try {
                    outputEnded = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0 || info.size == 0) {
                        continue;
                    }
                    try (Image image = codec.getOutputImage(output)) {
                        if (image == null) {
                            throw new IOException("Decoder does not expose flexible YUV output images");
                        }
                        return copyFrame(image, info.presentationTimeUs, codec.getOutputFormat(output));
                    }
                } finally {
                    codec.releaseOutputBuffer(output, false);
                }
            }
        }
        return null;
    }

    private Frame copyFrame(Image image, long ptsUs, MediaFormat format) throws IOException {
        if (image.getFormat() != ImageFormat.YUV_420_888) {
            throw new IOException("Unsupported image format: " + image.getFormat());
        }
        Rect crop = image.getCropRect();
        int width = crop.width();
        int height = crop.height();
        long chromaWidth = (width + 1L) / 2;
        long chromaHeight = (height + 1L) / 2;
        long size = (long) width * height + 2 * chromaWidth * chromaHeight;
        if (width <= 0 || height <= 0 || size > MAX_FRAME_BYTES) {
            throw new IOException("Video frame exceeds 8 MiB I420 limit: " + width + "x" + height);
        }
        // Reserve before allocation, including the new frame and the lookahead.
        while (!cache.isEmpty() && (retainedBytes + size > CACHE_BYTES
                || cache.size() >= MAX_FRAMES - 1)) {
            retainedBytes -= cache.removeFirst().pixels.capacity();
        }
        ByteBuffer pixels = ByteBuffer.allocate((int) size);
        Image.Plane[] planes = image.getPlanes();
        if (planes.length != 3) {
            throw new IOException("Expected three YUV planes");
        }
        for (int plane = 0; plane < 3; plane++) {
            int divisor = plane == 0 ? 1 : 2;
            int columns = plane == 0 ? width : (int) chromaWidth;
            int rows = plane == 0 ? height : (int) chromaHeight;
            copyPlane(planes[plane].getBuffer(), pixels, columns, rows,
                    planes[plane].getRowStride(), planes[plane].getPixelStride(), crop.left / divisor, crop.top / divisor);
        }
        pixels.flip();
        retainedBytes += (int) size;
        Frame previous = cache.peekLast();
        if (previous != null && ptsUs < previous.ptsUs) {
            throw new IOException("Decoder output PTS is not ordered");
        }
        return new Frame(ptsUs, width, height, rotationDegrees,
                color(format, "color-standard"), color(format, "color-range"),
                color(format, "color-transfer"), pixels);
    }

    static void copyPlane(ByteBuffer input, ByteBuffer pixels, int columns, int rows,
            int rowStride, int pixelStride, int left, int top) throws IOException {
        ByteBuffer source = input.duplicate();
        long base = source.position() + (long) top * rowStride + (long) left * pixelStride;
        long end = base + (long) (rows - 1) * rowStride + (long) (columns - 1) * pixelStride;
        if (rowStride <= 0 || pixelStride <= 0 || base < 0 || end >= source.limit()) {
            throw new IOException("Invalid YUV plane crop/stride bounds");
        }
        for (int row = 0; row < rows; row++) {
            int offset = (int) (base + (long) row * rowStride);
            if (pixelStride == 1) {
                source.position(offset);
                source.get(pixels.array(), pixels.position(), columns);
                pixels.position(pixels.position() + columns);
            } else {
                for (int column = 0; column < columns; column++) {
                    pixels.put(source.get(offset + column * pixelStride));
                }
            }
        }
    }

    private int color(MediaFormat format, String key) {
        return integer(format, key, integer(outputFormat, key, integer(trackFormat, key, 0)));
    }

    private static int integer(MediaFormat format, String key, int absent) {
        return format.containsKey(key) ? format.getInteger(key) : absent;
    }

    private void closeAfterFailure(IOException failure) {
        try {
            close();
        } catch (RuntimeException releaseError) {
            failure.addSuppressed(releaseError);
        }
    }

    /** Idempotent. Release errors are surfaced after attempting both releases. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        cache.clear();
        lookahead = null;
        retainedBytes = 0;
        RuntimeException failure = null;
        if (codec != null) {
            try {
                codec.release();
            } catch (RuntimeException error) {
                failure = error;
            } finally {
                codec = null;
            }
        }
        if (extractor != null) {
            try {
                extractor.release();
            } catch (RuntimeException error) {
                if (failure == null) {
                    failure = error;
                } else {
                    failure.addSuppressed(error);
                }
            } finally {
                extractor = null;
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
