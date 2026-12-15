package com.charting.backend.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("rProps")
public class RProperties {

    private String dataDir = "data-not-configured";
    private String indexDir = "build/r-index";
    private int maxRows = 2500;

    public String getDataDir() {
        return dataDir;
    }

    public void setDataDir(String dataDir) {
        this.dataDir = dataDir;
    }

    public String getIndexDir() {
        return indexDir;
    }

    public void setIndexDir(String indexDir) {
        this.indexDir = indexDir;
    }

    public int getMaxRows() {
        return maxRows;
    }

    public void setMaxRows(int maxRows) {
        this.maxRows = maxRows;
    }
}
