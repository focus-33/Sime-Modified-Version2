package com.shiyu.sime;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Idempotent multiset union for native sentence-history paragraph blocks. */
final class NativeLearningMerger {
    private NativeLearningMerger() {}

    static List<String> merge(List<String> existing, List<String> imported) {
        List<String> result = new ArrayList<>();
        if (existing == null || existing.size() < 2) return result;
        result.add(existing.get(0));
        result.add(existing.get(1));

        List<String> existingBlocks = blocks(existing);
        List<String> importedBlocks = blocks(imported);
        Map<String, Integer> existingCounts = counts(existingBlocks);
        Map<String, Integer> importedSeen = new HashMap<>();

        // Preserve every existing occurrence: repeated paragraphs represent
        // real repeated user selections and contribute to the native model.
        for (String block : existingBlocks) appendBlock(result, block);

        // Merge multiplicities by maximum. This preserves repeated selections
        // within a backup while making an identical backup import idempotent.
        for (String block : importedBlocks) {
            int seen = importedSeen.containsKey(block) ? importedSeen.get(block) + 1 : 1;
            importedSeen.put(block, seen);
            int alreadyPresent = existingCounts.containsKey(block) ? existingCounts.get(block) : 0;
            if (seen > alreadyPresent) appendBlock(result, block);
        }
        return result;
    }

    private static List<String> blocks(List<String> lines) {
        List<String> result = new ArrayList<>();
        if (lines == null) return result;
        StringBuilder block = new StringBuilder();
        for (int i = 2; i <= lines.size(); i++) {
            String line = i == lines.size() ? "" : lines.get(i);
            if (line == null || line.isEmpty()) {
                if (block.length() > 0) {
                    result.add(block.toString());
                    block.setLength(0);
                }
            } else {
                if (block.length() > 0) block.append('\n');
                block.append(line);
            }
        }
        return result;
    }

    private static Map<String, Integer> counts(List<String> blocks) {
        Map<String, Integer> result = new HashMap<>();
        for (String block : blocks) {
            Integer count = result.get(block);
            result.put(block, count == null ? 1 : count + 1);
        }
        return result;
    }

    private static void appendBlock(List<String> out, String block) {
        String[] rows = block.split("\\n", -1);
        for (String row : rows) out.add(row);
        out.add("");
    }
}
