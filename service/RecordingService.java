package service;

import com.charting.backend.config.RadarProperties;
import com.charting.backend.data.RecordingCatalog;
import com.charting.backend.data.RecordingData;
import com.charting.backend.data.StoredTimeline;
import com.charting.backend.data.TimelineIndexer;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;

@Service
public class RecordingService {

    private final RecordingCatalog catalog;
    private final RProperties properties;

    public RecordingService(RecordingCatalog catalog, RProperties properties) {
        this.catalog = catalog;
        this.properties = properties;
    }

    public RecordingData require(String recordingId) {
        return catalog.find(recordingId)
                .orElseThrow(
                        () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown recording " + recordingId));
    }

    public List<StoredTimeline> requireName(String recordingId, String name) {
        List<StoredTimeline> timelines = require(recordingId).named(name);
        if (timelines.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown name " + name);
        }
        return timelines;
    }

    public WindowIndexes indexes(StoredTimeline timeline, double start, double end, int maxRows) {
        if (end < start) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "end is before start");
        }
        if (end - start > TimelineIndexer.MAX_SPAN_SECONDS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ask for at most 30 seconds");
        }
        if (timeline.size() == 0) {
            return new WindowIndexes(1, List.of());
        }
        int from = timeline.latestIndex(start);
        if (from < 0) {
            from = 0;
        }
        int to = timeline.firstAfter(end);
        int count = Math.max(0, to - from);
        int stride = Math.max(1, (int) Math.ceil(count / (double) Math.max(1, maxRows)));
        List<Integer> indexes = new ArrayList<>();
        for (int index = from; index < to; index += stride) {
            indexes.add(index);
        }
        if (!indexes.isEmpty() && indexes.get(indexes.size() - 1) != to - 1) {
            indexes.add(to - 1);
        }
        return new WindowIndexes(stride, indexes);
    }

    public static final class WindowIndexes {
        private final int stride;
        private final List<Integer> indexes;

        public WindowIndexes(int stride, List<Integer> indexes) {
            this.stride = stride;
            this.indexes = indexes;
        }

        public int stride() {
            return stride;
        }

        public List<Integer> indexes() {
            return indexes;
        }
    }

    public int maxRows(Integer requested) {
        if (requested == null) {
            return properties.getMaxRows();
        }
        return Math.max(1, Math.min(20000, requested));
    }
}
