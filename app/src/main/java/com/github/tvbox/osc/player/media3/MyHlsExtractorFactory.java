package com.github.tvbox.osc.player.media3;

import static androidx.media3.common.util.Assertions.checkNotNull;

import android.annotation.SuppressLint;
import android.net.Uri;
import android.text.TextUtils;

import androidx.annotation.Nullable;
import androidx.media3.common.FileTypes;
import androidx.media3.common.Format;
import androidx.media3.common.Metadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.TimestampAdjuster;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.hls.HlsExtractorFactory;
import androidx.media3.exoplayer.hls.HlsTrackMetadataEntry;
import androidx.media3.exoplayer.hls.WebvttExtractor;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.mp3.Mp3Extractor;
import androidx.media3.extractor.mp4.FragmentedMp4Extractor;
import androidx.media3.extractor.ts.Ac3Extractor;
import androidx.media3.extractor.ts.Ac4Extractor;
import androidx.media3.extractor.ts.AdtsExtractor;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;

import com.google.androidx.media3.exoplayer.extractor.ts.MyTsExtractor;
import com.google.common.primitives.Ints;

import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

@UnstableApi
public final class MyHlsExtractorFactory implements HlsExtractorFactory {
    private static final int[] DEFAULT_EXTRACTOR_ORDER = new int[]{
            FileTypes.MP4,
            FileTypes.WEBVTT,
            FileTypes.TS,
            FileTypes.ADTS,
            FileTypes.AC3,
            FileTypes.AC4,
            FileTypes.MP3
    };

    @DefaultTsPayloadReaderFactory.Flags
    private final int payloadReaderFactoryFlags;
    private final boolean exposeCea608WhenMissingDeclarations;

    public MyHlsExtractorFactory() {
        this(0, true);
    }

    public MyHlsExtractorFactory(int payloadReaderFactoryFlags, boolean exposeCea608WhenMissingDeclarations) {
        this.payloadReaderFactoryFlags = payloadReaderFactoryFlags;
        this.exposeCea608WhenMissingDeclarations = exposeCea608WhenMissingDeclarations;
    }

    private static void addFileTypeIfValidAndNotPresent(@FileTypes.Type int fileType, List<Integer> fileTypes) {
        if (Ints.indexOf(DEFAULT_EXTRACTOR_ORDER, fileType) == -1 || fileTypes.contains(fileType)) {
            return;
        }
        fileTypes.add(fileType);
    }

    private static MyTsExtractor createTsExtractor(
            @DefaultTsPayloadReaderFactory.Flags int userProvidedFlags,
            boolean exposeCea608WhenMissingDeclarations,
            Format format,
            @Nullable List<Format> muxedCaptionFormats,
            TimestampAdjuster timestampAdjuster) {
        @DefaultTsPayloadReaderFactory.Flags
        int flags = DefaultTsPayloadReaderFactory.FLAG_IGNORE_SPLICE_INFO_STREAM | userProvidedFlags;
        if (muxedCaptionFormats != null) {
            flags |= DefaultTsPayloadReaderFactory.FLAG_OVERRIDE_CAPTION_DESCRIPTORS;
        } else if (exposeCea608WhenMissingDeclarations) {
            muxedCaptionFormats = Collections.singletonList(
                    new Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_CEA608).build());
        } else {
            muxedCaptionFormats = Collections.emptyList();
        }
        @Nullable String codecs = format.codecs;
        if (!TextUtils.isEmpty(codecs)) {
            if (!MimeTypes.containsCodecsCorrespondingToMimeType(codecs, MimeTypes.AUDIO_AAC)) {
                flags |= DefaultTsPayloadReaderFactory.FLAG_IGNORE_AAC_STREAM;
            }
            if (!MimeTypes.containsCodecsCorrespondingToMimeType(codecs, MimeTypes.VIDEO_H264)) {
                flags |= DefaultTsPayloadReaderFactory.FLAG_IGNORE_H264_STREAM;
            }
        }
        return new MyTsExtractor(
                MyTsExtractor.MODE_HLS,
                timestampAdjuster,
                new DefaultTsPayloadReaderFactory(flags, muxedCaptionFormats));
    }

    private static FragmentedMp4Extractor createFragmentedMp4Extractor(
            TimestampAdjuster timestampAdjuster,
            Format format,
            @Nullable List<Format> muxedCaptionFormats) {
        return new FragmentedMp4Extractor(
                isFmp4Variant(format) ? FragmentedMp4Extractor.FLAG_ENABLE_EMSG_TRACK : 0,
                timestampAdjuster,
                null,
                muxedCaptionFormats != null ? muxedCaptionFormats : Collections.emptyList());
    }

    private static boolean isFmp4Variant(Format format) {
        Metadata metadata = format.metadata;
        if (metadata == null) return false;
        for (int i = 0; i < metadata.length(); i++) {
            Metadata.Entry entry = metadata.get(i);
            if (entry instanceof HlsTrackMetadataEntry) {
                return !((HlsTrackMetadataEntry) entry).variantInfos.isEmpty();
            }
        }
        return false;
    }

    private static boolean sniffQuietly(Extractor extractor, ExtractorInput input) throws IOException {
        boolean result = false;
        try {
            result = extractor.sniff(input);
        } catch (EOFException ignored) {
            // Sniff failed at EOF.
        } finally {
            input.resetPeekPosition();
        }
        return result;
    }

    @Override
    public MyBundledHlsMediaChunkExtractor createExtractor(
            Uri uri,
            Format format,
            @Nullable List<Format> muxedCaptionFormats,
            TimestampAdjuster timestampAdjuster,
            Map<String, List<String>> responseHeaders,
            ExtractorInput sniffingExtractorInput,
            PlayerId playerId) throws IOException {
        @FileTypes.Type int formatType = FileTypes.inferFileTypeFromMimeType(format.sampleMimeType);
        @FileTypes.Type int headerType = FileTypes.inferFileTypeFromResponseHeaders(responseHeaders);
        @FileTypes.Type int uriType = FileTypes.inferFileTypeFromUri(uri);

        List<Integer> fileTypeOrder = new ArrayList<>(DEFAULT_EXTRACTOR_ORDER.length);
        addFileTypeIfValidAndNotPresent(formatType, fileTypeOrder);
        addFileTypeIfValidAndNotPresent(headerType, fileTypeOrder);
        addFileTypeIfValidAndNotPresent(uriType, fileTypeOrder);
        for (int fileType : DEFAULT_EXTRACTOR_ORDER) {
            addFileTypeIfValidAndNotPresent(fileType, fileTypeOrder);
        }

        @Nullable Extractor fallback = null;
        sniffingExtractorInput.resetPeekPosition();
        for (int i = 0; i < fileTypeOrder.size(); i++) {
            int fileType = fileTypeOrder.get(i);
            Extractor extractor = checkNotNull(
                    createExtractorByFileType(fileType, format, muxedCaptionFormats, timestampAdjuster));
            if (sniffQuietly(extractor, sniffingExtractorInput)) {
                return new MyBundledHlsMediaChunkExtractor(extractor, format, timestampAdjuster);
            }
            if (fallback == null
                    && (fileType == formatType || fileType == headerType
                    || fileType == uriType || fileType == FileTypes.TS)) {
                fallback = extractor;
            }
        }
        return new MyBundledHlsMediaChunkExtractor(checkNotNull(fallback), format, timestampAdjuster);
    }

    @SuppressLint("SwitchIntDef")
    @Nullable
    private Extractor createExtractorByFileType(
            @FileTypes.Type int fileType,
            Format format,
            @Nullable List<Format> muxedCaptionFormats,
            TimestampAdjuster timestampAdjuster) {
        switch (fileType) {
            case FileTypes.WEBVTT:
                return new WebvttExtractor(format.language, timestampAdjuster);
            case FileTypes.ADTS:
                return new AdtsExtractor();
            case FileTypes.AC3:
                return new Ac3Extractor();
            case FileTypes.AC4:
                return new Ac4Extractor();
            case FileTypes.MP3:
                return new Mp3Extractor(0, 0);
            case FileTypes.MP4:
                return createFragmentedMp4Extractor(timestampAdjuster, format, muxedCaptionFormats);
            case FileTypes.TS:
                return createTsExtractor(
                        payloadReaderFactoryFlags,
                        exposeCea608WhenMissingDeclarations,
                        format,
                        muxedCaptionFormats,
                        timestampAdjuster);
            default:
                return null;
        }
    }
}
