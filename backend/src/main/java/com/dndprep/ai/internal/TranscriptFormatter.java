package com.dndprep.ai.internal;

import com.dndprep.prep.TranscriptTurn;
import com.dndprep.prep.TranscriptTurnRole;
import java.util.List;

final class TranscriptFormatter {

    private TranscriptFormatter() {}

    static String render(List<TranscriptTurn> turns) {
        StringBuilder text = new StringBuilder();
        for (TranscriptTurn turn : turns) {
            if (!text.isEmpty()) {
                text.append('\n');
            }
            text.append(turn.role() == TranscriptTurnRole.PLAYER ? "PLAYER" : "DIRECTOR")
                .append(": ")
                .append(turn.content());
        }
        return text.toString();
    }
}
