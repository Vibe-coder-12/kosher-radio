package org.kosherradio;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.TransferListener;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Lets the player read a station's recording ({@link Recorder}) while it is still being made.
 * Addresses look like rec://STATION?b=OFFSET: play from that byte; at the end of what is
 * recorded so far it waits for more, so playing at the end is listening live. Any other address
 * goes to the usual data source.
 */
@OptIn(markerClass = UnstableApi.class)
final class RecordingDataSource extends BaseDataSource {

    static final String SCHEME = "rec";

    static String address(String stationId, long byteOffset) {
        return SCHEME + "://" + stationId + "?b=" + byteOffset;
    }

    static final class Factory implements DataSource.Factory {
        private final Context context;

        Factory(Context context) {
            this.context = context.getApplicationContext();
        }

        @NonNull
        @Override
        public DataSource createDataSource() {
            return new Router(new RecordingDataSource(), new DefaultDataSource.Factory(context).createDataSource());
        }
    }

    private Uri uri;
    private Recorder recorder;
    private RandomAccessFile raf;
    private long position;
    private boolean opened;

    private RecordingDataSource() {
        super(/* isNetwork= */ false);
    }

    @Override
    public long open(@NonNull DataSpec spec) throws IOException {
        uri = spec.uri;
        transferInitializing(spec);
        recorder = Recorder.get(uri.getHost());
        if (recorder == null) throw new IOException("Not recording");
        long start = 0;
        try {
            String b = uri.getQueryParameter("b");
            if (b != null) start = Long.parseLong(b);
        } catch (NumberFormatException ignored) {
        }
        position = start + spec.position;
        try {
            if (!recorder.waitFor(position, 20_000)) {
                IOException f = recorder.failure();
                throw f != null ? f : new IOException("No sound from the station");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Stopped");
        }
        raf = new RandomAccessFile(recorder.file, "r");
        opened = true;
        transferStarted(spec);
        return C.LENGTH_UNSET;
    }

    @Override
    public int read(@NonNull byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) return 0;
        try {
            if (!recorder.waitFor(position, 20_000)) {
                if (!recorder.isRunning() && recorder.failure() == null) return C.RESULT_END_OF_INPUT;
                IOException f = recorder.failure();
                throw f != null ? f : new IOException("The station stopped sending");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Stopped");
        }
        long available = recorder.bytes() - position;
        int n = (int) Math.min(length, available);
        raf.seek(position);
        n = raf.read(buffer, offset, n);
        if (n <= 0) return C.RESULT_END_OF_INPUT;
        position += n;
        bytesTransferred(n);
        return n;
    }

    @Nullable
    @Override
    public Uri getUri() {
        return uri;
    }

    @Override
    public void close() throws IOException {
        uri = null;
        try {
            if (raf != null) raf.close();
        } finally {
            raf = null;
            if (opened) {
                opened = false;
                transferEnded();
            }
        }
    }

    /** Sends rec:// to the recording and everything else to the usual data source. */
    private static final class Router implements DataSource {
        private final DataSource recording, other;
        private DataSource current;

        Router(DataSource recording, DataSource other) {
            this.recording = recording;
            this.other = other;
        }

        @Override
        public void addTransferListener(@NonNull TransferListener listener) {
            recording.addTransferListener(listener);
            other.addTransferListener(listener);
        }

        @Override
        public long open(@NonNull DataSpec spec) throws IOException {
            current = SCHEME.equals(spec.uri.getScheme()) ? recording : other;
            return current.open(spec);
        }

        @Override
        public int read(@NonNull byte[] buffer, int offset, int length) throws IOException {
            return current.read(buffer, offset, length);
        }

        @Nullable
        @Override
        public Uri getUri() {
            return current == null ? null : current.getUri();
        }

        @NonNull
        @Override
        public Map<String, List<String>> getResponseHeaders() {
            return current == null ? Collections.emptyMap() : current.getResponseHeaders();
        }

        @Override
        public void close() throws IOException {
            if (current != null) current.close();
            current = null;
        }
    }
}
