package io.github.huoyucat.distributedsky.minecraft;

import io.github.huoyucat.distributedsky.common.SnapshotHash;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRules;

import java.util.Comparator;

/**
 * Cross-process fingerprint for the global rules that influence shard ticks.
 * Object.toString() is deliberately forbidden because it is not a wire format.
 */
public final class CanonicalGameRules {
    private CanonicalGameRules() {
    }

    public static String hash(GameRules rules) {
        String canonical = rules.availableRules()
                .sorted(Comparator.comparing(rule ->
                        rule.getIdentifierWithFallback().toString()))
                .map(rule -> rule.getIdentifierWithFallback()
                        + "=" + valueAsString(rules, rule) + "\n")
                .collect(java.util.stream.Collectors.joining());
        return SnapshotHash.sha256(canonical);
    }

    private static <T> String valueAsString(GameRules rules, GameRule<T> rule) {
        return rules.getAsString(rule);
    }
}
