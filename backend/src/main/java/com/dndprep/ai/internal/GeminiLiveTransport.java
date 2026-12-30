package com.dndprep.ai.internal;

import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.Nullable;

/** Transport seam for one Gemini Live BidiGenerateContent upstream connection. */
interface GeminiLiveTransport {

    LiveUpstream open(LiveConnectRequest request, LiveListener listener);

    record LiveConnectRequest(String model, String systemInstruction, @Nullable String resumptionHandle) {}

    interface LiveUpstream {

        CompletableFuture<Void> sendText(String text);

        void close();

        void abort();
    }

    interface LiveListener {

        void onOpen();

        void onText(String text);

        void onClose(int statusCode, String reason);

        void onError(Throwable error);
    }
}
