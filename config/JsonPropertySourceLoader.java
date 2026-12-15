package com.charting.backend.config;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.env.PropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.Resource;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class JsonPropertySourceLoader implements PropertySourceLoader {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Override
    public String[] getFileExtensions() {
        return new String[]{"json"};
    }

    @Override
    public List<PropertySource<?>> load(String name, Resource resource) throws IOException {
        try (InputStream input = resource.getInputStream()) {
            Map<String, Object> root = MAPPER.readValue(input, new TypeReference<>() {});
            Map<String, Object> flat = new LinkedHashMap<>();
            flatten("", root, flat);
            return Collections.singletonList(new MapPropertySource(name, flat));
        }
    }

    private void flatten(String prefix, Object value, Map<String, Object> out) {
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String next = prefix.isEmpty() ? entry.getKey().toString() : prefix + "." + entry.getKey();
                flatten(next, entry.getValue(), out);
            }
            return;
        }
        if (value != null) {
            out.put(prefix, value);
        }
    }
}
