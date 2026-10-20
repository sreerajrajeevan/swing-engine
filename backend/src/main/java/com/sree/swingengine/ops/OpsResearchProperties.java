package com.sree.swingengine.ops;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Explicit parameters for RESEARCH_RUN. No protected partition has a default. */
@Component
@ConfigurationProperties(prefix = "ops.research")
public class OpsResearchProperties {
    public enum Intent { REPRODUCE_CONSUMED, ONE_TIME_PROTECTED }

    private String datasetId;
    private String strategyId;
    private String partition;
    private Intent intent;
    private String claimFile;
    private String resultsDirectory = "docs/operations-console/results";

    public String getDatasetId() { return datasetId; }
    public void setDatasetId(String value) { datasetId = value; }
    public String getStrategyId() { return strategyId; }
    public void setStrategyId(String value) { strategyId = value; }
    public String getPartition() { return partition; }
    public void setPartition(String value) { partition = value; }
    public Intent getIntent() { return intent; }
    public void setIntent(Intent value) { intent = value; }
    public String getClaimFile() { return claimFile; }
    public void setClaimFile(String value) { claimFile = value; }
    public String getResultsDirectory() { return resultsDirectory; }
    public void setResultsDirectory(String value) { resultsDirectory = value; }
}
