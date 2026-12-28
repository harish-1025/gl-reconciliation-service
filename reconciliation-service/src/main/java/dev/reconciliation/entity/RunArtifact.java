package dev.reconciliation.entity;

public enum RunArtifact {
    WORKSHEET("WorkingSheet.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    FEEDER_DRAFT("GLFeeder_DRAFT.csv", "text/csv;charset=UTF-8"),
    FINAL_FEEDER("GLFeeder.csv", "text/csv;charset=UTF-8");

    public final String filename;
    public final String mediaType;

    RunArtifact(String filename, String mediaType) {
        this.filename = filename;
        this.mediaType = mediaType;
    }
}
