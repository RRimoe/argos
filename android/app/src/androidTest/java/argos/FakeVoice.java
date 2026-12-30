package argos;

import android.content.Intent;
import android.os.Bundle;
import android.os.RemoteException;
import android.speech.RecognitionService;
import android.speech.SpeechRecognizer;
import java.util.ArrayList;

/**
 * Servizio vocale finto: due frasi, poi silenzio. In Java perché gira da solo,
 * fuori dal processo dell'app, dove le librerie di Kotlin non ci sono.
 */
public class FakeVoice extends RecognitionService {
    private static int turn = 0;

    @Override
    protected void onStartListening(Intent intent, Callback callback) {
        try {
            callback.readyForSpeech(new Bundle());
            String language = intent.getStringExtra("android.speech.extra.LANGUAGE");
            turn++;
            if (turn % 3 == 0) {
                callback.error(SpeechRecognizer.ERROR_SPEECH_TIMEOUT);
                return;
            }
            ArrayList<String> said = new ArrayList<>();
            said.add("frase " + turn % 3 + " " + language);
            Bundle results = new Bundle();
            results.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, said);
            callback.results(results);
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    protected void onStopListening(Callback callback) {}

    @Override
    protected void onCancel(Callback callback) {}
}
