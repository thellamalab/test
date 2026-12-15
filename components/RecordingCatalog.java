package components;

import com.components.backend.config.RProperties;
import com.components.backend.data.TimelineIndexer.IndexedFile;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

@Component
public class RecordingCatalog {

    private static final Logger log = LoggerFactory.getLogger(RecordingCatalog.class);

    private final Map<String, RecordingData> recordings = new LinkedHashMap<>();

    public RecordingCatalog(RProperties properties) throws IOException {
        Path root = resolve(properties.getDataDir());
        Path indexRoot = resolve(properties.getIndexDir());
        if (!Files.isDirectory(root)) {
            log.warn("Data directory {} is missing", root);
            return;
        }
        try (DirectoryStream<Path> folders = Files.newDirectoryStream(root, Files::isDirectory)) {
            for (Path folder : folders) {
                RecordingData recording = loadFolder(folder, indexRoot);
                recordings.put(folder.getFileName().toString(), recording);
                log.info("Indexed {} timeline(s) from {}", recording.timelines().size(), folder.getFileName());
            }
        }
    }

    public Optional<RecordingData> find(String recordingId) {
        return Optional.ofNullable(recordings.get(recordingId));
    }

    @PreDestroy
    public void close() throws IOException {
        IOException failure = null;
        for (RecordingData recording : recordings.values()) {
            try {
                recording.close();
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

    private RecordingData loadFolder(Path folder, Path indexRoot) throws IOException {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> csvs = Files.newDirectoryStream(folder, "*.csv")) {
            for (Path file : csvs) {
                files.add(file);
            }
        }
        files.sort(Comparator.comparing(path -> path.getFileName().toString()));
        if (files.isEmpty()) {
            return new RecordingData(List.of(), Map.of());
        }
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(4, files.size()));
        try {
            List<Future<IndexedFile>> tasks = new ArrayList<>();
            for (Path file : files) {
                Path indexFile = indexRoot.resolve(indexName(file));
                tasks.add(pool.submit(() -> TimelineIndexer.open(file, indexFile)));
            }
            List<IndexedFile> opened = new ArrayList<>();
            Map<String, StoredTimeline> timelines = new LinkedHashMap<>();
            for (Future<IndexedFile> task : tasks) {
                IndexedFile indexed = task.get();
                opened.add(indexed);
                for (StoredTimeline timeline : indexed.timelines()) {
                    timelines.put(timeline.id(), timeline);
                }
            }
            List<Map.Entry<String, StoredTimeline>> ordered = new ArrayList<>(timelines.entrySet());
            ordered.sort(Map.Entry.comparingByKey());
            Map<String, StoredTimeline> sorted = new LinkedHashMap<>();
            for (Map.Entry<String, StoredTimeline> entry : ordered) {
                sorted.put(entry.getKey(), entry.getValue());
            }
            return new RecordingData(opened, sorted);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while indexing " + folder, exception);
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause() == null ? exception : exception.getCause();
            if (cause instanceof IOException io) {
                throw io;
            }
            throw new IOException("Could not index " + folder, cause);
        } finally {
            pool.shutdown();
        }
    }

    private static Path resolve(String directory) {
        Path path = Path.of(directory);
        if (!path.isAbsolute()) {
            path = Path.of(System.getProperty("user.dir")).resolve(path).normalize();
        }
        return path;
    }

    private static String indexName(Path csv) {
        String path = csv.toAbsolutePath().normalize().toString();
        return Integer.toHexString(path.hashCode()) + "-" + csv.getFileName();
    }
}
