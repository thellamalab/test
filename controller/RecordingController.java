package controller;

import com.controller.backend.data.RecordingData;
import com.controller.backend.data.StoredTimeline;
import com.controller.backend.data.StoredTimeline.Sample;
import com.controller.backend.generated.api.RecordingsApi;
import com.controller.backend.generated.model.MessageSnapshot;
import com.controller.backend.generated.model.Recording;
import com.controller.backend.generated.model.RecordingWindow;
import com.controller.backend.generated.model.TimelineMessage;
import com.controller.backend.generated.model.TimelineSlice;
import com.controller.backend.generated.model.TimelineSummary;
import com.controller.backend.service.RecordingService;
import com.controller.backend.service.RecordingService.WindowIndexes;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

@RestController
public class RecordingController implements RecordingsApi {

    private static final MediaType CSV = MediaType.parseMediaType("text/csv");

    private final RecordingService recordings;
    private final WindowCache windows = new WindowCache();

    public RecordingController(RecordingService recordings) {
        this.recordings = recordings;
    }

    @Override
    public ResponseEntity<Recording> getRecording(String recordingId) {
        RecordingData recording = recordings.require(recordingId);
        List<TimelineSummary> timelines = recording.timelines().stream().map(this::summary).toList();
        return ResponseEntity.ok(new Recording(recordingId, recording.start(), recording.end(), timelines));
    }

    @Override
    public ResponseEntity<MessageSnapshot> getMessagesAt(String recordingId, Double time) {
        RecordingData recording = recordings.require(recordingId);
        List<TimelineMessage> messages = new ArrayList<>();
        try {
            for (StoredTimeline timeline : recording.timelines()) {
                int index = timeline.activeIndex(time);
                if (index >= 0) {
                    messages.add(message(timeline, timeline.sample(index)));
                }
            }
        } catch (IOException exception) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Could not read the timeline index");
        }
        return ResponseEntity.ok(new MessageSnapshot(recordingId, time, messages));
    }

    @Override
    public ResponseEntity<RecordingWindow> getRecordingWindow(
            String recordingId, Double start, Double end, Integer maxRows) {
        int limit = recordings.maxRows(maxRows);
        String key = recordingId + ":" + Math.round(start * 1000) + ":" + Math.round(end * 1000) + ":" + limit;
        synchronized (windows) {
            RecordingWindow cached = windows.get(key);
            if (cached != null) {
                return ResponseEntity.ok(cached);
            }
        }
        RecordingData recording = recordings.require(recordingId);
        List<TimelineSlice> slices;
        try {
            slices = recording.timelines().parallelStream().map(timeline -> {
                try {
                    return slice(timeline, start, end, limit);
                } catch (IOException exception) {
                    throw new UncheckedIOException(exception);
                }
            }).toList();
        } catch (UncheckedIOException exception) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Could not read the timeline index");
        }
        RecordingWindow window = new RecordingWindow(recordingId, start, end, slices);
        synchronized (windows) {
            windows.put(key, window);
        }
        return ResponseEntity.ok(window);
    }

    @Override
    public ResponseEntity<Resource> streamNameCsv(String recordingId, String name) {
        List<StoredTimeline> timelines = recordings.requireName(recordingId, name);
        try {
            return ResponseEntity.ok().contentType(CSV).body(new ByteArrayResource(csvBytes(timelines)));
        } catch (IOException exception) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Could not write CSV");
        }
    }

    private TimelineSummary summary(StoredTimeline timeline) {
        return new TimelineSummary(
                timeline.id(),
                timeline.name(),
                timeline.size(),
                timeline.start(),
                timeline.end(),
                timeline.columns());
    }

    private TimelineSlice slice(StoredTimeline timeline, double start, double end, int maxRows) throws IOException {
        WindowIndexes window = recordings.indexes(timeline, start, end, maxRows);
        List<Integer> indexes = window.indexes();
        List<TimelineMessage> messages = new ArrayList<>(indexes.size());
        if (!indexes.isEmpty()) {
            int from = indexes.get(0);
            List<Sample> block = timeline.samples(from, indexes.get(indexes.size() - 1) + 1);
            for (int index : indexes) {
                messages.add(message(timeline, block.get(index - from)));
            }
        }
        return new TimelineSlice(timeline.id(), timeline.name(), messages.size(), window.stride(), messages);
    }

    private TimelineMessage message(StoredTimeline timeline, Sample sample) {
        return new TimelineMessage(
                sample.time(),
                timeline.name(),
                timeline.id(),
                new LinkedHashMap<>(sample.fields()));
    }

    private byte[] csvBytes(List<StoredTimeline> timelines) throws IOException {
        LinkedHashSet<String> columns = new LinkedHashSet<>();
        List<PlacedRow> rows = new ArrayList<>();
        for (StoredTimeline timeline : timelines) {
            columns.addAll(timeline.columns());
            List<Sample> samples = timeline.samples(0, timeline.size());
            for (Sample sample : samples) {
                rows.add(new PlacedRow(timeline, sample));
            }
        }
        rows.sort(Comparator.comparingDouble(PlacedRow::time).thenComparing(row -> row.timeline.id()));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (Writer writer = new OutputStreamWriter(output, StandardCharsets.UTF_8)) {
            writer.write("time,name");
            for (String column : columns) {
                writer.write(',');
                writer.write(column);
            }
            writer.write('\n');
            for (PlacedRow row : rows) {
                writer.write(Double.toString(row.time()));
                writer.write(',');
                writer.write(row.timeline.name());
                for (String column : columns) {
                    writer.write(',');
                    String value = row.sample.fields().get(column);
                    if (value != null) {
                        writer.write(value);
                    }
                }
                writer.write('\n');
            }
        }
        return output.toByteArray();
    }

    private static final class PlacedRow {
        private final StoredTimeline timeline;
        private final Sample sample;

        private PlacedRow(StoredTimeline timeline, Sample sample) {
            this.timeline = timeline;
            this.sample = sample;
        }

        private double time() {
            return sample.time();
        }
    }

    private static final class WindowCache extends LinkedHashMap<String, RecordingWindow> {
        private WindowCache() {
            super(16, 0.75f, true);
        }

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, RecordingWindow> eldest) {
            return size() > 8;
        }
    }
}
