package com.charting.backend.data;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Turns one CSV into two text files:
 * a bucket CSV a person can open, and a fixed-width index of time plus byte
 * offset.
 */
public final class TimelineIndexer {

    public static final double BUCKET_SECONDS = 0.05;
    public static final double MAX_SPAN_SECONDS = 30;

    private static final int TIME_WIDTH = 13;
    private static final int OFFSET_WIDTH = 12;
    static final int INDEX_LINE_WIDTH = TIME_WIDTH + 1 + OFFSET_WIDTH;

    private TimelineIndexer() {
    }

    public static IndexedFile open(Path csv, Path indexBase) throws IOException {
        Path indexFile = Path.of(indexBase.toString() + ".idx");
        Path bucketsFile = Path.of(indexBase.toString() + ".buckets.csv");
        try {
            Files.deleteIfExists(Path.of(indexBase.toString() + ".ridx"));
        } catch (IOException ignored) {
            // may still have the binary index open.
        }
        if (needsRebuild(csv, indexFile, bucketsFile)) {
            write(csv, indexFile, bucketsFile);
        }
        FileChannel buckets = FileChannel.open(bucketsFile, StandardOpenOption.READ);
        try {
            return new IndexedFile(buckets, read(indexFile, buckets));
        } catch (IOException exception) {
            buckets.close();
            throw exception;
        }
    }

    private static boolean needsRebuild(Path csv, Path indexFile, Path bucketsFile) throws IOException {
        if (!Files.isRegularFile(indexFile) || !Files.isRegularFile(bucketsFile)) {
            return true;
        }
        Map<String, String> header = readHeader(indexFile);
        return !String.valueOf(Files.size(csv)).equals(header.get("source-bytes"))
                || !String.valueOf(Files.getLastModifiedTime(csv).toMillis()).equals(header.get("source-modified-ms"))
                || !String.valueOf(Files.size(bucketsFile)).equals(header.get("buckets-bytes"))
                || !"50".equals(header.get("bucket-ms"));
    }

    private static Map<String, String> readHeader(Path indexFile) throws IOException {
        Map<String, String> header = new LinkedHashMap<>();
        try (BufferedReader reader = Files.newBufferedReader(indexFile)) {
            String line;
            while ((line = reader.readLine()) != null && !line.startsWith("timeline ")) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int space = line.indexOf(' ');
                if (space > 0) {
                    header.put(line.substring(0, space), line.substring(space + 1));
                }
            }
        }
        return header;
    }

    private static void write(Path csv, Path indexFile, Path bucketsFile) throws IOException {
        List<Build> timelines = scan(csv);
        Files.createDirectories(indexFile.getParent());
        Path bucketsTemp = Path.of(bucketsFile.toString() + ".tmp");
        Path indexTemp = Path.of(indexFile.toString() + ".tmp");
        List<Written> written = new ArrayList<>();
        try (FileChannel channel = FileChannel.open(
                bucketsTemp,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE)) {
            for (Build timeline : timelines) {
                written.add(writeTimeline(channel, timeline));
            }
        }
        long bucketsBytes = Files.size(bucketsTemp);
        byte[] indexBytes = indexText(csv, bucketsBytes, written).getBytes(StandardCharsets.UTF_8);
        Files.write(indexTemp, indexBytes);
        move(bucketsTemp, bucketsFile);
        move(indexTemp, indexFile);
    }

    private static Written writeTimeline(FileChannel channel, Build timeline) throws IOException {
        List<String> columns = List.copyOf(timeline.columns);
        long[] bounds = new long[timeline.samples.size() + 1];
        double[] times = new double[timeline.samples.size()];
        for (int index = 0; index < timeline.samples.size(); index++) {
            bounds[index] = channel.position();
            times[index] = timeline.samples.get(index).time;
            byte[] line = csvLine(timeline.name, columns, timeline.samples.get(index)).getBytes(StandardCharsets.UTF_8);
            writeFully(channel, ByteBuffer.wrap(line));
        }
        bounds[timeline.samples.size()] = channel.position();
        return new Written(timeline.id, timeline.name, columns, times, bounds);
    }

    private static String indexText(Path csv, long bucketsBytes, List<Written> timelines) throws IOException {
        StringBuilder text = new StringBuilder();
        text.append("# Bucket index. Each timeline keeps the latest row in each 50 ms bucket.\n");
        text.append(
                "# The number pairs below are time in seconds, then the byte offset of that row in the buckets CSV.\n");
        text.append("source-bytes ").append(Files.size(csv)).append('\n');
        text.append("source-modified-ms ").append(Files.getLastModifiedTime(csv).toMillis()).append('\n');
        text.append("buckets-bytes ").append(bucketsBytes).append('\n');
        text.append("bucket-ms 50\n");
        for (Written timeline : timelines) {
            text.append("timeline ")
                    .append(timeline.id)
                    .append(' ')
                    .append(timeline.name)
                    .append(' ')
                    .append(timeline.times.length)
                    .append(' ')
                    .append(timeline.bounds[timeline.times.length])
                    .append(' ')
                    .append(String.join(",", timeline.columns))
                    .append('\n');
            for (int index = 0; index < timeline.times.length; index++) {
                text.append(indexLine(timeline.times[index], timeline.bounds[index]));
            }
        }
        return text.toString();
    }

    static String indexLine(double time, long offset) throws IOException {
        String timeText = String.format(Locale.US, "%013.3f", time);
        String offsetText = String.format(Locale.US, "%012d", offset);
        if (timeText.length() != TIME_WIDTH || offsetText.length() != OFFSET_WIDTH) {
            throw new IOException("Bucket time or offset does not fit the index line");
        }
        return timeText + " " + offsetText + "\n";
    }

    private static List<StoredTimeline> read(Path indexFile, FileChannel buckets) throws IOException {
        List<StoredTimeline> timelines = new ArrayList<>();
        try (BufferedReader reader = Files.newBufferedReader(indexFile)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith("timeline ")) {
                    continue;
                }
                String[] parts = line.split(" ", 6);
                if (parts.length < 5) {
                    throw new IOException("Bad timeline header in " + indexFile);
                }
                String id = parts[1];
                String name = parts[2];
                int samples = Integer.parseInt(parts[3]);
                long endByte = Long.parseLong(parts[4]);
                List<String> columns = parts.length == 6 && !parts[5].isEmpty()
                        ? List.of(parts[5].split(",", -1))
                        : List.of();
                double[] time = new double[samples];
                long[] bounds = new long[samples + 1];
                for (int index = 0; index < samples; index++) {
                    String sample = reader.readLine();
                    if (sample == null || sample.length() != INDEX_LINE_WIDTH) {
                        throw new IOException("Bad bucket index line in " + indexFile);
                    }
                    time[index] = Double.parseDouble(sample.substring(0, TIME_WIDTH));
                    bounds[index] = Long.parseLong(sample.substring(TIME_WIDTH + 1));
                }
                bounds[samples] = endByte;
                timelines.add(new StoredTimeline(id, name, columns, time, bounds, buckets));
            }
        }
        return timelines;
    }

    private static List<Build> scan(Path csv) throws IOException {
        Map<String, Build> timelines = new LinkedHashMap<>();
        try (BufferedReader reader = Files.newBufferedReader(csv)) {
            String header = reader.readLine();
            if (header == null) {
                return List.of();
            }
            String[] names = header.split(",", -1);
            int timeIndex = indexOf(names, "time");
            int timestampIndex = indexOf(names, "timestamp");
            if (timeIndex < 0 && timestampIndex < 0) {
                throw new IOException("CSV needs a time or timestamp column: " + csv);
            }
            int nameIndex = indexOf(names, "name");
            int trackIndex = indexOf(names, "trackId");
            String fallbackName = csv.getFileName().toString().replaceFirst("\\.csv$", "");
            List<Integer> fieldIndexes = new ArrayList<>();
            List<String> fieldNames = new ArrayList<>();
            for (int index = 0; index < names.length; index++) {
                if (index == timeIndex || index == timestampIndex || index == nameIndex || names[index].isEmpty()) {
                    continue;
                }
                fieldIndexes.add(index);
                fieldNames.add(names[index]);
            }
            Map<String, String> fields = new LinkedHashMap<>();
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    continue;
                }
                String[] cells = line.split(",", -1);
                double time = timeIndex >= 0
                        ? parseDouble(cells, timeIndex)
                        : parseDouble(cells, timestampIndex) / 1000.0;
                if (Double.isNaN(time)) {
                    continue;
                }
                String rowName = nameIndex >= 0 ? cell(cells, nameIndex) : "";
                if (rowName.isEmpty()) {
                    rowName = fallbackName;
                }
                String trackId = trackIndex >= 0 ? cell(cells, trackIndex) : "";
                String timelineId = trackId.isEmpty() ? rowName : rowName + ":" + trackId;
                fields.clear();
                for (int index = 0; index < fieldIndexes.size(); index++) {
                    String value = cell(cells, fieldIndexes.get(index));
                    if (!value.isEmpty()) {
                        fields.put(fieldNames.get(index), value);
                    }
                }
                String name = rowName;
                timelines.computeIfAbsent(timelineId, id -> new Build(id, name)).add(time, fields);
            }
        }
        List<Build> built = new ArrayList<>();
        for (Build timeline : timelines.values()) {
            timeline.finish();
            if (!timeline.samples.isEmpty()) {
                built.add(timeline);
            }
        }
        built.sort((left, right) -> left.id.compareTo(right.id));
        return built;
    }

    private static String csvLine(String name, List<String> columns, HeldRow row) {
        StringBuilder line = new StringBuilder();
        line.append(csv(Double.toString(row.time))).append(',').append(csv(name));
        for (String column : columns) {
            line.append(',');
            String value = row.fields.get(column);
            if (value != null) {
                line.append(csv(value));
            }
        }
        line.append('\n');
        return line.toString();
    }

    private static String csv(String value) {
        value = value.replace('\r', ' ').replace('\n', ' ');
        if (value.indexOf(',') < 0 && value.indexOf('"') < 0) {
            return value;
        }
        return '"' + value.replace("\"", "\"\"") + '"';
    }

    private static int indexOf(String[] names, String name) {
        for (int index = 0; index < names.length; index++) {
            if (name.equals(names[index])) {
                return index;
            }
        }
        return -1;
    }

    private static String cell(String[] cells, int index) {
        if (index < 0 || index >= cells.length) {
            return "";
        }
        return cells[index].trim();
    }

    private static double parseDouble(String[] cells, int index) {
        String raw = cell(cells, index);
        if (raw.isEmpty()) {
            return Double.NaN;
        }
        return Double.parseDouble(raw);
    }

    private static void writeFully(FileChannel channel, ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) {
            channel.write(buffer);
        }
    }

    private static void move(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException exception) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static final class IndexedFile implements AutoCloseable {
        private final FileChannel channel;
        private final List<StoredTimeline> timelines;

        public IndexedFile(FileChannel channel, List<StoredTimeline> timelines) {
            this.channel = channel;
            this.timelines = timelines;
        }

        public FileChannel channel() {
            return channel;
        }

        public List<StoredTimeline> timelines() {
            return timelines;
        }

        @Override
        public void close() throws IOException {
            channel.close();
        }
    }

    private static final class Written {
        private final String id;
        private final String name;
        private final List<String> columns;
        private final double[] times;
        private final long[] bounds;

        private Written(String id, String name, List<String> columns, double[] times, long[] bounds) {
            this.id = id;
            this.name = name;
            this.columns = columns;
            this.times = times;
            this.bounds = bounds;
        }
    }

    private static final class HeldRow {
        private final double time;
        private final Map<String, String> fields;

        private HeldRow(double time, Map<String, String> fields) {
            this.time = time;
            this.fields = fields;
        }
    }

    private static final class Build {
        private final String id;
        private final String name;
        private final LinkedHashSet<String> columns = new LinkedHashSet<>();
        private final List<HeldRow> samples = new ArrayList<>();
        private final Map<String, String> held = new LinkedHashMap<>();
        private long bucket = Long.MIN_VALUE;
        private double heldTime;
        private boolean holding;

        private Build(String id, String name) {
            this.id = id;
            this.name = name;
        }

        private void add(double time, Map<String, String> fields) {
            long next = Math.round(time * 1000.0) / 50L;
            if (holding && next != bucket) {
                flush();
            }
            bucket = next;
            heldTime = time;
            held.clear();
            held.putAll(fields);
            columns.addAll(fields.keySet());
            holding = true;
        }

        private void finish() {
            if (holding) {
                flush();
            }
        }

        private void flush() {
            samples.add(new HeldRow(heldTime, new LinkedHashMap<>(held)));
            holding = false;
        }
    }
}
