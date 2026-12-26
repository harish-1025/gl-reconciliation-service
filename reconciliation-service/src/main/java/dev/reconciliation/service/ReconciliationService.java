package dev.reconciliation.service;

import dev.reconciliation.entity.BalanceSnapshot;
import dev.reconciliation.entity.BalanceComparison;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

@Service
public class ReconciliationService {
    public List<BalanceComparison> compare(List<BalanceSnapshot> sourceOfTruth, List<BalanceSnapshot> reported) {
        var authoritativeAmounts = index(sourceOfTruth, "Source of truth");
        var reportedAmounts = index(reported, "Reported extract");
        var keys = new LinkedHashSet<>(authoritativeAmounts.keySet());
        keys.addAll(reportedAmounts.keySet());

        return keys.stream()
                .map(key -> compareAmounts(key, authoritativeAmounts.get(key), reportedAmounts.get(key)))
                .toList();
    }

    private static Map<BalanceSnapshot.Key, BigDecimal> index(List<BalanceSnapshot> snapshots, String source) {
        Map<BalanceSnapshot.Key, BigDecimal> amounts = new LinkedHashMap<>();
        for (BalanceSnapshot snapshot : snapshots) {
            if (amounts.putIfAbsent(snapshot.key(), snapshot.amount()) != null) {
                throw new IllegalArgumentException(source + " contains a duplicate balance key: " + snapshot.key());
            }
        }
        return amounts;
    }

    public static BalanceComparison compareAmounts(
            BalanceSnapshot.Key key, BigDecimal authoritative, BigDecimal reported) {
        if (authoritative == null) {
            return new BalanceComparison(key, BalanceComparison.Status.MISSING_SOURCE_OF_TRUTH,
                    null, reported, null);
        }
        if (reported == null) {
            return new BalanceComparison(key, BalanceComparison.Status.MISSING_REPORTED,
                    authoritative, null, null);
        }

        BigDecimal difference = authoritative.subtract(reported);
        var status = difference.signum() == 0 ? BalanceComparison.Status.MATCHED : BalanceComparison.Status.MISMATCH;
        return new BalanceComparison(key, status, authoritative, reported, difference);
    }
}
