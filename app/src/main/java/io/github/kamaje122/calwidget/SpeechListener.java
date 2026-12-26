package io.github.kamaje122.calwidget;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.List;

/** The phone's own dictation: text while speaking, loudness, and the result. Main thread only. */
final class SpeechListener {

    interface Callbacks {
        void onPartial(String text);

        /** @param level loudness from 0 to 1 */
        void onLevel(float level);

        /** @param text empty when nothing was heard */
        void onText(String text);

        /** Dictation cannot be used now, such as without a network or without Chinese. */
        void onUnavailable();
    }

    private final Context context;
    private final Callbacks callbacks;
    private SpeechRecognizer recognizer;

    SpeechListener(Context context, Callbacks callbacks) {
        this.context = context;
        this.callbacks = callbacks;
    }

    boolean isListening() {
        return recognizer != null;
    }

    void start() {
        stop();
        final SpeechRecognizer r = SpeechRecognizer.createSpeechRecognizer(context);
        recognizer = r;
        r.setRecognitionListener(new RecognitionListener() {
            private String heard = "";

            /** Whatever still arrives after {@link #stop} is ignored. */
            private void finish(Runnable next) {
                if (recognizer != r) return;
                stop();
                next.run();
            }

            @Override
            public void onPartialResults(Bundle results) {
                String text = textOf(results);
                if (recognizer != r || text.trim().isEmpty()) return;
                heard = text;
                callbacks.onPartial(text);
            }

            @Override
            public void onRmsChanged(float rmsdB) {
                // About -2 to 10 dB.
                if (recognizer == r) callbacks.onLevel(Math.max(0f, Math.min(1f, (rmsdB + 2f) / 12f)));
            }

            @Override
            public void onResults(Bundle results) {
                String text = textOf(results);
                finish(() -> callbacks.onText(text.trim().isEmpty() ? heard : text));
            }

            @Override
            public void onError(int error) {
                finish(() -> {
                    if (!heard.isEmpty()) {
                        callbacks.onText(heard);
                    } else if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                        callbacks.onText("");
                    } else {
                        callbacks.onUnavailable();
                    }
                });
            }

            @Override
            public void onReadyForSpeech(Bundle params) {
            }

            @Override
            public void onBeginningOfSpeech() {
            }

            @Override
            public void onBufferReceived(byte[] buffer) {
            }

            @Override
            public void onEndOfSpeech() {
            }

            @Override
            public void onEvent(int eventType, Bundle params) {
            }
        });
        r.startListening(intent().putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true));
    }

    /** Done speaking: use what was heard so far instead of waiting for a pause. */
    void finishSpeaking() {
        if (recognizer != null) recognizer.stopListening();
    }

    void stop() {
        SpeechRecognizer r = recognizer;
        if (r == null) return;
        recognizer = null;
        r.cancel();
        r.destroy();
    }

    static Intent intent() {
        return new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-TW");
    }

    private static String textOf(Bundle b) {
        List<String> all = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return all == null || all.isEmpty() || all.get(0) == null ? "" : all.get(0);
    }
}
