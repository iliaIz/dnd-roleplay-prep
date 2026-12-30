package com.dndprep.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class VoiceAudioQueueTest {

    @Test
    void dropsOldestAudioFramesAtCapacityWhileKeepingOrder() throws Exception {
        VoiceAudioQueue queue = new VoiceAudioQueue();
        for (int i = 0; i < 60; i++) {
            assertThat(queue.offerAudio(new byte[] {(byte) i}, i)).isTrue();
        }

        assertThat(queue.audioSize()).isEqualTo(VoiceAudioQueue.MAX_AUDIO_FRAMES);
        assertThat(queue.size()).isEqualTo(VoiceAudioQueue.MAX_AUDIO_FRAMES);

        List<Integer> payloads = new ArrayList<>();
        List<Long> generations = new ArrayList<>();
        for (int i = 0; i < VoiceAudioQueue.MAX_AUDIO_FRAMES; i++) {
            VoiceAudioQueue.Entry entry = queue.poll();
            assertThat(entry.isAudio()).isTrue();
            payloads.add((int) entry.audio()[0]);
            generations.add(entry.generation());
        }
        for (int i = 0; i < 50; i++) {
            assertThat(payloads.get(i)).isEqualTo(10 + i);
            assertThat(generations.get(i)).isEqualTo(10 + i);
        }
        assertThat(queue.audioSize()).isZero();
        assertThat(queue.size()).isZero();
    }

    @Test
    void neverDropsControlEventsWhenAudioOverflows() throws Exception {
        VoiceAudioQueue queue = new VoiceAudioQueue();
        queue.offerControl("{\"type\":\"first\"}");
        for (int i = 0; i < 30; i++) {
            queue.offerAudio(new byte[] {(byte) i}, 1L);
        }
        queue.offerControl("{\"type\":\"second\"}");
        for (int i = 30; i < 70; i++) {
            queue.offerAudio(new byte[] {(byte) i}, 2L);
        }
        queue.offerControl("{\"type\":\"third\"}");

        assertThat(queue.audioSize()).isEqualTo(50);
        assertThat(queue.size()).isEqualTo(53);

        List<String> controls = new ArrayList<>();
        List<Integer> audio = new ArrayList<>();
        while (queue.size() > 0) {
            VoiceAudioQueue.Entry entry = queue.poll();
            if (entry.isAudio()) {
                audio.add((int) entry.audio()[0]);
            } else {
                controls.add(entry.control());
            }
        }
        assertThat(controls).containsExactly(
            "{\"type\":\"first\"}",
            "{\"type\":\"second\"}",
            "{\"type\":\"third\"}"
        );
        assertThat(audio).hasSize(50);
        assertThat(audio.getFirst()).isEqualTo(20);
        assertThat(audio.getLast()).isEqualTo(69);
    }

    @Test
    void clearAudioRemovesOnlyAudioAndKeepsControls() throws Exception {
        VoiceAudioQueue queue = new VoiceAudioQueue();
        queue.offerAudio(new byte[] {1, 2}, 3L);
        queue.offerControl("keep-1");
        queue.offerAudio(new byte[] {3, 4}, 3L);
        queue.offerControl("keep-2");

        assertThat(queue.clearAudio()).isEqualTo(2);
        assertThat(queue.audioSize()).isZero();
        assertThat(queue.size()).isEqualTo(2);

        VoiceAudioQueue.Entry first = queue.poll();
        VoiceAudioQueue.Entry second = queue.poll();
        assertThat(first.isAudio()).isFalse();
        assertThat(first.control()).isEqualTo("keep-1");
        assertThat(second.isAudio()).isFalse();
        assertThat(second.control()).isEqualTo("keep-2");
    }

    @Test
    void closeWakesPollAndRejectsNewEntries() throws Exception {
        VoiceAudioQueue queue = new VoiceAudioQueue();
        queue.offerControl("last");
        queue.close();

        VoiceAudioQueue.Entry entry = queue.poll();
        assertThat(entry.control()).isEqualTo("last");
        assertThat(queue.poll()).isNull();
        assertThat(queue.offerAudio(new byte[] {1}, 1L)).isFalse();
        assertThat(queue.offerControl("ignored")).isFalse();
    }
}
