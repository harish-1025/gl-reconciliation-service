package dev.reconciliation.entity;

import java.util.List;
import java.util.UUID;
import java.time.LocalDate;

public record RunView(UUID id, String cycle, String status, String failure,
                      List<ExtractType> received, long matches, long discrepancies,
                      String verificationStatus, Integer issueCount, List<String> pnsForReview,
                      LocalDate executionDate, String feederStatus, String feederMessage) {}
