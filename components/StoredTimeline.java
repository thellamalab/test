package com.charting.backend.data;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class StoredTimeline {

    private final String id;
    private final String name;
    private final List<String> columns;
    private final double[] time;
    private final long[] bounds;
    private final FileChannel channel;

    public StoredTimeline(
            String id,
            String name,
            List<String> columns,
            double[] time,
            long[] bounds,
            FileChannel channel) {
        this.id = id;
        this.name = name;
        this.columns = columns;
        this.time = time;
        this.bounds = bounds;
        this.channel = channel;
    }

    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    public int size() {
        return time.length;
    }

    public double start() {
        return time.length == 0 ? 0 : time[0];
    }

    public double end() {
        return time.length == 0 ? 0 : time[time.length - 1];
    }

    public double time(int index) {
        return time[index];
    }

    public List<String> columns() {
        return columns;
    }

    public int latestIndex(double target) {
        int low = 0;
        int high = time.length;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (time[mid] <= target) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return low - 1;
    }

    public int activeIndex(double target) {
        int index = latestIndex(target);
        if (index < 0) {
            return -1;
        }
        if (index == time.length - 1 && target > time[index]) {
            return -1;
        }
        return index;
    }

    public int firstAfter(double target) {
        int low = 0;
        int high = time.length;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (time[mid] <= target) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return low;
    }

    public Sample sample(int index) throws IOException {
        return samples(index, index + 1).get(0);
    }

    public List<Sample> samples(int from, int to) throws IOException {
        if (from >= to) {
            return List.of();
        }
        String text = new String(
                readBytes(bounds[from], Math.toIntExact(bounds[to] - bounds[from])),
                StandardCharsets.UTF_8);
        String[] lines = text.split("\n", -1);
        List<Sample> samples = new ArrayList<>(to - from);
        int line = 0;
        for (int index = from; index < to; index++) {
            while (line < lines.length && lines[line].isEmpty()) {
                line++;
            }
            if (line >= lines.length) {
                throw new EOFException("Bucket CSV ended early");
            }
            samples.add(new Sample(time[index], fields(lines[line])));
            line++;
        }
        return samples;
    }

    private Map<String, String> fields(String line) {
        List<String> cells = parseCsv(line);
        Map<String, String> fields = new LinkedHashMap<>();
        for (int index = 0; index < columns.size(); index++) {
            int cell = index + 2;
            if (cell < cells.size() && !cells.get(cell).isEmpty()) {
                fields.put(columns.get(index), cells.get(cell));
            }
        }
        return fields;
    }

    private static List<String> parseCsv(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int index = 0; index < line.length(); index++) {
            char character = line.charAt(index);
            if (quoted) {
                if (character == '"') {
                    if (index + 1 < line.length() && line.charAt(index + 1) == '"') {
                        cell.append('"');
                        index++;
                    } else {
                        quoted = false;
                    }
                } else {
                    cell.append(character);
                }
            } else if (character == '"') {
                quoted = true;
            } else if (character == ',') {
                cells.add(cell.toString());
                cell.setLength(0);
            } else if (character != '\r') {
                cell.append(character);
            }
        }
        cells.add(cell.toString());
        return cells;
    }

    private byte[] readBytes(long position, int length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        long cursor = position;
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer, cursor);
            if (read < 0) {
                throw new EOFException("Timeline index ended early");
            }
            cursor += read;
        }
        return buffer.array();
    }

    public static final class Sample {
        private final double time;
        private final Map<String, String> fields;

        public Sample(double time, Map<String, String> fields) {
            this.time = time;
            this.fields = fields;
        }

        public double time() {
            return time;
        }

        public Map<String, String> fields() {
            return fields;
        }
    }
}
