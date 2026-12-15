package com.charting.backend.data;

import com.charting.backend.data.TimelineIndexer.IndexedFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class RecordingData implements AutoCloseable {

    private final List<IndexedFile> files;
    private final Map<String, StoredTimeline> timelines;
    private final Map<String, List<StoredTimeline>> byName;

    public RecordingData(List<IndexedFile> files, Map<String, StoredTimeline> timelines) {
        this.files = files;
        this.timelines = timelines;
        Map<String, List<StoredTimeline>> grouped = new LinkedHashMap<>();
        for (StoredTimeline timeline : timelines.values()) {
            grouped.computeIfAbsent(timeline.name(), name -> new ArrayList<>()).add(timeline);
        }
        this.byName = Map.copyOf(grouped);
    }

    public List<StoredTimeline> timelines() {
        return List.copyOf(timelines.values());
    }

    public List<StoredTimeline> named(String name) {
        return byName.getOrDefault(name, List.of());
    }

    public double start() {
        return timelines.values().stream().mapToDouble(StoredTimeline::start).min().orElse(0);
    }

    public double end() {
        return timelines.values().stream().mapToDouble(StoredTimeline::end).max().orElse(0);
    }

    @Override
    public void close() throws IOException {
        IOException failure = null;
        for (IndexedFile file : files) {
            try {
                file.close();
            } catch (IOException exception) {
                if (failure == null) {
                    failure = exception;
                } else {
                    failure.addSuppressed(exception);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
