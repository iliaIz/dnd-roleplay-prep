package com.dndprep.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dndprep.prep.CoachFeedback;
import com.dndprep.prep.TranscriptTurn;
import com.dndprep.prep.TranscriptTurnRole;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class AiResponseParserTest {

    private final AiResponseParser parser = new AiResponseParser(JsonMapper.shared());

    @Test
    void parsesValidBlitzResponse() {
        var output = parser.parseBlitz("""
            {"reply":"  Кто ты?  ","complete":true,"anchors":[" Якорь ","Второй"]}
            """);
        assertThat(output.reply()).isEqualTo("Кто ты?");
        assertThat(output.complete()).isTrue();
        assertThat(output.anchors()).containsExactly("Якорь", "Второй");
    }

    @Test
    void rejectsMalformedAndIncompleteBlitzResponses() {
        for (String text : List.of(
            "not json",
            "[]",
            "{\"reply\":\"x\",\"complete\":false}",
            "{\"reply\":\"x\",\"complete\":\"false\",\"anchors\":[]}",
            "{\"reply\":\" \",\"complete\":false,\"anchors\":[]}",
            "{\"reply\":\"x\",\"complete\":false,\"anchors\":[1]}",
            "{\"reply\":\"x\",\"complete\":false,\"anchors\":[],\"extra\":1}"
        )) {
            assertThatThrownBy(() -> parser.parseBlitz(text)).isInstanceOf(AiResponseException.class);
        }
    }

    @Test
    void parsesChallengesOnlyWithThreeToFiveNonBlankItems() {
        var challenges = parser.parseChallenges("""
            {"challenges":[
              {"title":" Один ","triggerCue":" Условие "},
              {"title":"Два","triggerCue":"Другое"},
              {"title":"Три","triggerCue":"Третье"}
            ]}
            """);
        assertThat(challenges).hasSize(3);
        assertThat(challenges.getFirst().title()).isEqualTo("Один");
        assertThat(challenges.getFirst().triggerCue()).isEqualTo("Условие");

        for (String text : List.of(
            "{\"challenges\":[]}",
            "{\"challenges\":[{\"title\":\"Один\",\"triggerCue\":\"x\"},{\"title\":\"Два\",\"triggerCue\":\"y\"}]}",
            "{\"challenges\":[{\"title\":\"1\",\"triggerCue\":\"x\"},{\"title\":\"2\",\"triggerCue\":\"x\"},{\"title\":\"3\",\"triggerCue\":\"x\"},{\"title\":\"4\",\"triggerCue\":\"x\"},{\"title\":\"5\",\"triggerCue\":\"x\"},{\"title\":\"6\",\"triggerCue\":\"x\"}]}",
            "{\"challenges\":[{\"title\":\"1\",\"triggerCue\":\"x\"},{\"title\":\"2\",\"triggerCue\":\"x\"},{\"title\":\"  \",\"triggerCue\":\"x\"}]}",
            "{\"challenges\":[{\"title\":\"1\"}]}"
        )) {
            assertThatThrownBy(() -> parser.parseChallenges(text)).isInstanceOf(AiResponseException.class);
        }
    }

    @Test
    void acceptsDirectorFixtureWithExactPlayerQuotes() throws IOException {
        List<TranscriptTurn> turns = fixtureTurns("scene_valiant.json");
        String response = fixture("director_valiant_response.json");

        CoachFeedback feedback = parser.parseDirector(response, turns);

        assertThat(feedback.schemaVersion()).isEqualTo(1);
        assertThat(feedback.inCharacterHits()).hasSize(1);
        assertThat(feedback.inCharacterHits().getFirst().quote()).isEqualTo("Мы пришли с миром");
        assertThat(feedback.outOfCharacterBreaks()).hasSize(1);
        assertThat(feedback.outOfCharacterBreaks().getFirst().quote()).isEqualTo("Я не отступаю");
        assertThat(feedback.suggestedStateUpdates().emotionalTone()).isEqualTo("Решимость");
        assertThat(feedback.suggestedStateUpdates().activeHooks()).containsExactly("Фонарь", "Клятва архивной стражи");
        assertThat(feedback.newChallenges()).hasSize(2);
    }

    @Test
    void rejectsDirectorFakeQuoteAndInvalidChallengeOrStateShape() throws IOException {
        List<TranscriptTurn> turns = fixtureTurns("scene_valiant.json");
        String fake = fixture("director_fake_quote_response.json");
        assertThatThrownBy(() -> parser.parseDirector(fake, turns))
            .isInstanceOf(AiResponseException.class)
            .hasMessageContaining("PLAYER turn");

        for (String text : List.of(
            directorWithNewChallenges("[]"),
            directorWithNewChallenges("[{\"title\":\"1\",\"triggerCue\":\"x\"},{\"title\":\"2\",\"triggerCue\":\"x\"},{\"title\":\"3\",\"triggerCue\":\"x\"},{\"title\":\"4\",\"triggerCue\":\"x\"},{\"title\":\"5\",\"triggerCue\":\"x\"},{\"title\":\"6\",\"triggerCue\":\"x\"}]"),
            "{\"inCharacterHits\":[],\"outOfCharacterBreaks\":[],\"suggestedStateUpdates\":{\"emotionalTone\":\"x\"},\"newChallenges\":[{\"title\":\"1\",\"triggerCue\":\"x\"}]}",
            "{\"inCharacterHits\":[],\"outOfCharacterBreaks\":[],\"suggestedStateUpdates\":{\"emotionalTone\":\"x\",\"activeHooks\":\"not-array\"},\"newChallenges\":[{\"title\":\"1\",\"triggerCue\":\"x\"}]}",
            "{\"inCharacterHits\":[],\"outOfCharacterBreaks\":[],\"suggestedStateUpdates\":{\"emotionalTone\":\"x\",\"activeHooks\":[]},\"newChallenges\":[{\"title\":\"1\",\"triggerCue\":\"x\"}],\"extra\":true}"
        )) {
            assertThatThrownBy(() -> parser.parseDirector(text, turns)).isInstanceOf(AiResponseException.class);
        }
    }

    @Test
    void rendersTranscriptWithPlayerAndDirectorRoles() throws IOException {
        List<TranscriptTurn> turns = fixtureTurns("scene_valiant.json");
        assertThat(TranscriptFormatter.render(turns)).isEqualTo(
            "DIRECTOR: Стражник преграждает путь к архиву.\n"
                + "PLAYER: Я поднимаю фонарь и говорю: «Мы пришли с миром».\n"
                + "DIRECTOR: Он хмурится, но не обнажает меч.\n"
                + "PLAYER: Я не отступаю и напоминаю о клятве архивной стражи.");
    }

    @Test
    void promptRegistryLoadsAllVersionedArtifacts() {
        PromptRegistry registry = new PromptRegistry();
        assertThat(registry.version(PromptRegistry.BLITZ)).isEqualTo("blitz_v1");
        assertThat(registry.version(PromptRegistry.CHALLENGES)).isEqualTo("challenges_v1");
        assertThat(registry.version(PromptRegistry.POST_SCENE_DIRECTOR)).isEqualTo("post_scene_director_v1");
        assertThat(registry.text("blitz_v1")).contains("blitz_v1");
        assertThat(registry.text("challenges_v1")).contains("challenges_v1");
        assertThat(registry.text("post_scene_director_v1")).contains("post_scene_director_v1");
        assertThatThrownBy(() -> registry.get("missing_v1")).isInstanceOf(IllegalArgumentException.class);
    }

    private static String directorWithNewChallenges(String challenges) {
        return "{\"inCharacterHits\":[],\"outOfCharacterBreaks\":[],"
            + "\"suggestedStateUpdates\":{\"emotionalTone\":\"x\",\"activeHooks\":[]},"
            + "\"newChallenges\":" + challenges + "}";
    }

    private static String fixture(String name) throws IOException {
        return new String(new ClassPathResource("ai/transcripts/" + name).getInputStream().readAllBytes(),
            StandardCharsets.UTF_8);
    }

    private static List<TranscriptTurn> fixtureTurns(String name) throws IOException {
        JsonNode root = JsonMapper.shared().readTree(fixture(name));
        List<TranscriptTurn> turns = new ArrayList<>();
        OffsetDateTime now = OffsetDateTime.parse("2026-01-01T00:00:00Z");
        for (JsonNode turn : root.required("turns")) {
            turns.add(new TranscriptTurn(
                TranscriptTurnRole.valueOf(turn.required("role").asString()),
                turn.required("content").asString(),
                now
            ));
        }
        return turns;
    }
}
