package com.mylocal.create;

import android.graphics.Bitmap;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import java.io.File;
import java.nio.ByteBuffer;

/**
 * Encodes real H.264 MP4 video on-device using Android MediaCodec + MediaMuxer.
 * Frames are supplied as Bitmaps and converted to YUV420.
 */
public class Mp4Encoder {
    public interface FrameSource {
        Bitmap getFrame(int frameIndex, int totalFrames);
    }

    public interface ProgressListener {
        void onProgress(int percent);
    }

    public static File encode(File outFile, int width, int height, int fps, int totalFrames,
                              FrameSource source, ProgressListener progress) throws Exception {
        // YUV420 requires even dimensions
        width = width & ~1;
        height = height & ~1;
        if (outFile.exists()) outFile.delete();

        MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
        MediaCodec codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);

        MediaCodecInfo ci = codec.getCodecInfo();
        MediaCodecInfo.CodecCapabilities caps = ci.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC);
        int colorFormat = pickColorFormat(caps.colorFormats);
        boolean planar = colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar;

        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat);
        format.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(500_000, width * height * 4));
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        try { format.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR); } catch (Exception ignored) {}

        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        codec.start();

        MediaMuxer muxer = new MediaMuxer(outFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        int trackIndex = -1;
        boolean muxerStarted = false;
        boolean sawEos = false;

        int[] argb = new int[width * height];
        byte[] yuv = new byte[width * height * 3 / 2];
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long ptsStep = 1_000_000L / fps;

        try {
            int frameIndex = 0;
            while (!sawEos) {
                // Feed frames while we have input buffers
                while (frameIndex < totalFrames) {
                    int inIdx = codec.dequeueInputBuffer(10000);
                    if (inIdx < 0) break;
                    Bitmap raw = source.getFrame(frameIndex, totalFrames);
                    Bitmap scaled = toArgbExact(raw, width, height);
                    raw.recycle();
                    scaled.getPixels(argb, 0, width, 0, 0, width, height);
                    if (scaled != null) scaled.recycle();
                    toYuv420(argb, yuv, width, height, planar);

                    ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                    inBuf.clear();
                    inBuf.put(yuv, 0, yuv.length);
                    long pts = frameIndex * ptsStep;
                    codec.queueInputBuffer(inIdx, 0, yuv.length, pts, 0);
                    frameIndex++;
                    if (progress != null) progress.onProgress((frameIndex * 85) / totalFrames);
                }

                // Send EOS once all frames queued
                boolean queueEos = false;
                if (frameIndex >= totalFrames && !sawEos) {
                    int inIdx = codec.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        codec.queueInputBuffer(inIdx, 0, 0, totalFrames * ptsStep, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        queueEos = true;
                    } else {
                        // will retry next iteration
                    }
                }

                // Drain output
                boolean drainedSomething = false;
                while (true) {
                    int outIdx = codec.dequeueOutputBuffer(info, 10000);
                    if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break;
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (muxerStarted) throw new IllegalStateException("Format changed twice");
                        MediaFormat newFormat = codec.getOutputFormat();
                        trackIndex = muxer.addTrack(newFormat);
                        muxer.start();
                        muxerStarted = true;
                        continue;
                    }
                    if (outIdx < 0) continue;
                    drainedSomething = true;
                    ByteBuffer outBuf = codec.getOutputBuffer(outIdx);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        info.size = 0;
                    }
                    if (info.size > 0) {
                        if (!muxerStarted || trackIndex < 0) throw new IllegalStateException("Muxer not started");
                        outBuf.position(info.offset);
                        outBuf.limit(info.offset + info.size);
                        muxer.writeSampleData(trackIndex, outBuf, info);
                    }
                    codec.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        sawEos = true;
                        break;
                    }
                }

                if (!drainedSomething && !queueEos && frameIndex >= totalFrames) {
                    // keep polling briefly for EOS
                    Thread.sleep(10);
                }
            }
        } finally {
            try { codec.stop(); } catch (Exception ignored) {}
            try { codec.release(); } catch (Exception ignored) {}
            try { if (muxerStarted) muxer.stop(); } catch (Exception ignored) {}
            try { muxer.release(); } catch (Exception ignored) {}
        }

        if (progress != null) progress.onProgress(100);
        if (!outFile.exists() || outFile.length() == 0) throw new IllegalStateException("Video encoding produced an empty file");
        return outFile;
    }

    private static int pickColorFormat(int[] formats) {
        int semi = -1;
        for (int f : formats) {
            if (f == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) return f;
            if (f == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) semi = f;
        }
        if (semi != -1) return semi;
        for (int f : formats) {
            if (f == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible) return f;
        }
        return MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible;
    }

    private static Bitmap toArgbExact(Bitmap src, int w, int h) {
        if (src.getWidth() == w && src.getHeight() == h && src.getConfig() == Bitmap.Config.ARGB_8888) {
            return src.copy(Bitmap.Config.ARGB_8888, false);
        }
        Bitmap out = Bitmap.createScaledBitmap(src, w, h, true);
        if (out.getConfig() != Bitmap.Config.ARGB_8888) {
            Bitmap conv = out.copy(Bitmap.Config.ARGB_8888, false);
            out.recycle();
            return conv;
        }
        return out;
    }

    private static int clamp(int v) { return v < 0 ? 0 : (v > 255 ? 255 : v); }

    private static void toYuv420(int[] argb, byte[] yuv, int width, int height, boolean planar) {
        int frameSize = width * height;
        int yIndex = 0;
        int cIndex = frameSize;
        int uIndex = planar ? frameSize : frameSize + 1;
        int vIndex = planar ? (frameSize + frameSize / 4) : frameSize;

        for (int j = 0; j < height; j++) {
            for (int i = 0; i < width; i++) {
                int p = argb[j * width + i];
                int r = (p >> 16) & 0xff;
                int g = (p >> 8) & 0xff;
                int b = p & 0xff;

                int y = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                yuv[yIndex++] = (byte) clamp(y);

                // subsample chroma on 2x2 grid (top-left sample is fast and clean enough)
                if ((j & 1) == 0 && (i & 1) == 0 && j + 1 < height && i + 1 < width) {
                    int u = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                    int v = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                    if (planar) {
                        yuv[uIndex++] = (byte) clamp(u);
                        yuv[vIndex++] = (byte) clamp(v);
                    } else {
                        yuv[cIndex++] = (byte) clamp(u);
                        yuv[cIndex++] = (byte) clamp(v);
                    }
                }
            }
        }
    }
}
